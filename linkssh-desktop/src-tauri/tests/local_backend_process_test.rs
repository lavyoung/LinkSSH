// File::try_lock 与 Java FileLock 的互操作验证限定为当前 Windows 平台。
#![cfg(all(windows, feature = "bundled-backend"))]

#[path = "../src/local_api_protocol.rs"]
mod local_api_protocol;

#[path = "../src/local_api_session.rs"]
mod local_api_session;
#[path = "../src/local_backend_process.rs"]
mod local_backend_process;
#[path = "../src/local_backend_ready.rs"]
mod local_backend_ready;

use local_backend_process::LocalBackendProcess;
use std::fs::{self, File, OpenOptions};
use std::io;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

#[test]
fn rejects_missing_paths_and_directories_without_launching() {
    let directory = TestDirectory::new();
    let file = directory.path.join("placeholder.jar");
    fs::write(&file, b"test placeholder").unwrap();
    let missing = directory.path.join("missing");
    for (java, jar, expected) in [
        (&missing, &file, io::ErrorKind::NotFound),
        (&file, &missing, io::ErrorKind::NotFound),
        (&directory.path, &file, io::ErrorKind::InvalidInput),
        (&file, &directory.path, io::ErrorKind::InvalidInput),
    ] {
        let error = match LocalBackendProcess::spawn(java, jar, &directory.path.join("application"))
        {
            Ok(_) => panic!("invalid launch paths must fail"),
            Err(error) => error,
        };
        assert_eq!(error.kind(), expected);
    }
}

#[test]
fn preserves_operating_system_failure_for_non_executable_file() {
    let directory = TestDirectory::new();
    let file = directory.path.join("not executable.jar");
    fs::write(&file, b"test placeholder").unwrap();
    match LocalBackendProcess::spawn(&file, &file, &directory.path.join("application")) {
        Ok(_) => panic!("non-executable launch must fail"),
        Err(error) => assert!(error.raw_os_error().is_some()),
    }
}

#[test]
fn sends_startup_frame_and_keeps_control_pipe_open_until_stop() {
    let fixture = Fixture::compile("running backend with spaces.jar");
    let (mut backend, address) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    assert_eq!(address.to_string(), "127.0.0.1:49152");
    assert_ne!(backend.id(), 0);
    fixture.await_report();
    assert!(backend.try_wait().unwrap().is_none());
    backend.stop().unwrap();
    assert!(backend.try_wait().unwrap().is_some());
    backend.stop().unwrap();
    fixture.assert_lock_available();
}

#[test]
fn releases_process_owned_file_lock_when_owner_is_dropped() {
    let fixture = Fixture::compile("dropped backend.jar");
    let (backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    fixture.await_report();
    let monitor = fixture.open_lock();
    assert!(
        monitor.try_lock().is_err(),
        "fixture must hold its lock while running"
    );
    drop(backend);
    monitor
        .try_lock()
        .expect("dropping the owner must reclaim its process");
}

#[test]
fn preserves_natural_exit_status_and_allows_stopping_an_exited_process() {
    let fixture = Fixture::compile("exit backend.jar");
    let (mut backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    fixture.await_report();
    let deadline = Instant::now() + Duration::from_secs(10);
    loop {
        if let Some(status) = backend.try_wait().unwrap() {
            assert_eq!(status.code(), Some(7));
            break;
        }
        assert!(Instant::now() < deadline, "fixture exit deadline");
        thread::sleep(Duration::from_millis(20));
    }
    backend.stop().unwrap();
    fixture.assert_lock_available();
}

#[test]
fn stopping_one_owner_keeps_another_owned_process_running() {
    let first = Fixture::compile("first backend.jar");
    let second = Fixture::compile("second backend.jar");
    let (mut first_process, _) =
        LocalBackendProcess::spawn(&first.java, &first.jar, &first.data_root()).unwrap();
    let (mut second_process, _) =
        LocalBackendProcess::spawn(&second.java, &second.jar, &second.data_root()).unwrap();
    first.await_report();
    second.await_report();
    assert_ne!(first_process.id(), second_process.id());
    first_process.stop().unwrap();
    assert!(first_process.try_wait().unwrap().is_some());
    assert!(second_process.try_wait().unwrap().is_none());
    first.assert_lock_available();
    second_process.stop().unwrap();
    second.assert_lock_available();
}

#[test]
fn rejects_invalid_readiness_and_reclaims_the_process_before_returning() {
    let fixture = Fixture::compile("invalid readiness.jar");
    match LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()) {
        Ok(_) => panic!("invalid readiness must fail"),
        Err(error) => assert_eq!(error.kind(), io::ErrorKind::InvalidData),
    }
    fixture.await_report();
    fixture.assert_lock_available();
}

#[test]
fn rejects_exit_without_readiness_and_reclaims_resources() {
    let fixture = Fixture::compile("no-ready backend.jar");
    match LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()) {
        Ok(_) => panic!("early exit must fail"),
        Err(error) => assert_eq!(error.kind(), io::ErrorKind::UnexpectedEof),
    }
    fixture.await_report();
    fixture.assert_lock_available();
}

#[test]
fn enforces_real_startup_budget_and_reclaims_blocked_process() {
    let fixture = Fixture::compile("timeout backend.jar");
    let started = Instant::now();
    match LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()) {
        Ok(_) => panic!("missing readiness must time out"),
        Err(error) => assert_eq!(error.kind(), io::ErrorKind::TimedOut),
    }
    assert!(started.elapsed() >= Duration::from_secs(29));
    assert!(started.elapsed() < Duration::from_secs(40));
    fixture.await_report();
    fixture.assert_lock_available();
}

#[test]
fn rejects_relative_data_root_before_creating_any_application_directory() {
    let fixture = Fixture::compile("relative rejected.jar");
    match LocalBackendProcess::spawn(
        &fixture.java,
        &fixture.jar,
        Path::new("relative-application-data"),
    ) {
        Ok(_) => panic!("relative data directory must fail"),
        Err(error) => assert_eq!(error.kind(), io::ErrorKind::InvalidInput),
    }
    assert!(!fixture.data_root().exists());
    assert!(!PathBuf::from(format!("{}.report", fixture.jar.display())).exists());
}

#[test]
fn rejects_file_as_data_root_without_overwriting_it_or_launching() {
    let fixture = Fixture::compile("file root rejected.jar");
    fs::write(fixture.data_root(), b"existing test data").unwrap();
    assert!(LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).is_err());
    assert_eq!(
        fs::read(fixture.data_root()).unwrap(),
        b"existing test data"
    );
    assert!(!PathBuf::from(format!("{}.report", fixture.jar.display())).exists());
}

#[test]
fn preserves_existing_data_and_leaves_credential_creation_to_java() {
    let fixture = Fixture::compile("existing data.jar");
    fs::create_dir(fixture.data_root()).unwrap();
    let marker = fixture.data_root().join("existing.txt");
    fs::write(&marker, b"existing test data").unwrap();
    let (mut backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    fixture.await_report();
    assert_eq!(fs::read(marker).unwrap(), b"existing test data");
    assert!(!fixture.data_root().join("credentials").exists());
    backend.stop().unwrap();
}

#[test]
fn authorization_header_is_available_only_while_owned_process_runs() {
    let fixture = Fixture::compile("authorization running.jar");
    let (mut backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    let header = backend.authorization_header().unwrap();
    assert_eq!(header.len(), 71);
    assert!(header.starts_with("Bearer "));
    backend.stop().unwrap();
    match backend.authorization_header() {
        Ok(_) => panic!("stopped backend must reject authorization access"),
        Err(error) => assert_eq!(error.kind(), io::ErrorKind::ConnectionAborted),
    }
}

#[test]
fn authorization_header_is_rejected_after_natural_exit() {
    let fixture = Fixture::compile("exit authorization.jar");
    let (mut backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    let deadline = Instant::now() + Duration::from_secs(10);
    while backend.try_wait().unwrap().is_none() {
        assert!(Instant::now() < deadline, "fixture exit deadline");
        thread::sleep(Duration::from_millis(20));
    }
    match backend.authorization_header() {
        Ok(_) => panic!("exited backend must reject authorization access"),
        Err(error) => assert_eq!(error.kind(), io::ErrorKind::ConnectionAborted),
    }
}

#[test]
fn authorization_headers_are_owned_by_independent_process_sessions() {
    let first = Fixture::compile("first authorization.jar");
    let second = Fixture::compile("second authorization.jar");
    let (mut a, _) =
        LocalBackendProcess::spawn(&first.java, &first.jar, &first.data_root()).unwrap();
    let (mut b, _) =
        LocalBackendProcess::spawn(&second.java, &second.jar, &second.data_root()).unwrap();
    let first_header = a.authorization_header().unwrap();
    let repeated = a.authorization_header().unwrap();
    let second_header = b.authorization_header().unwrap();
    assert!(first_header.as_bytes() == repeated.as_bytes());
    assert!(first_header.as_bytes() != second_header.as_bytes());
    a.stop().unwrap();
    assert!(b.authorization_header().is_ok());
    b.stop().unwrap();
}

#[test]
fn shutdown_sends_exact_frame_and_eof_then_preserves_normal_exit() {
    let fixture = Fixture::compile("graceful backend.jar");
    let (mut backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    fixture.await_report();
    let report = PathBuf::from(format!("{}.shutdown", fixture.jar.display()));
    assert!(!report.exists(), "startup must keep the control pipe open");
    assert!(backend.try_wait().unwrap().is_none());
    backend.shutdown().unwrap();
    assert_eq!(backend.try_wait().unwrap().unwrap().code(), Some(0));
    assert_eq!(
        fs::read_to_string(report).unwrap(),
        "frame=true\neof=true\n"
    );
    fixture.assert_lock_available();
    backend.shutdown().unwrap();
    backend.stop().unwrap();
}

#[test]
fn shutdown_times_out_and_reclaims_an_unresponsive_process() {
    let fixture = Fixture::compile("ignore-shutdown backend.jar");
    let (mut backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    fixture.await_report();
    let started = Instant::now();
    backend.shutdown().unwrap();
    assert!(started.elapsed() >= Duration::from_secs(9));
    assert!(started.elapsed() < Duration::from_secs(15));
    assert!(backend.try_wait().unwrap().is_some());
    assert!(!PathBuf::from(format!("{}.shutdown", fixture.jar.display())).exists());
    fixture.assert_lock_available();
    backend.shutdown().unwrap();
}

#[test]
fn shutdown_preserves_an_already_exited_process_status() {
    let fixture = Fixture::compile("exit before shutdown.jar");
    let (mut backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    let deadline = Instant::now() + Duration::from_secs(10);
    while backend.try_wait().unwrap().is_none() {
        assert!(Instant::now() < deadline, "natural exit deadline");
        thread::sleep(Duration::from_millis(20));
    }
    backend.shutdown().unwrap();
    assert_eq!(backend.try_wait().unwrap().unwrap().code(), Some(7));
    fixture.assert_lock_available();
}

#[test]
fn shutdown_of_one_owner_keeps_the_other_process_running() {
    let first = Fixture::compile("first graceful.jar");
    let second = Fixture::compile("second graceful.jar");
    let (mut a, _) =
        LocalBackendProcess::spawn(&first.java, &first.jar, &first.data_root()).unwrap();
    let (mut b, _) =
        LocalBackendProcess::spawn(&second.java, &second.jar, &second.data_root()).unwrap();
    a.shutdown().unwrap();
    assert!(b.try_wait().unwrap().is_none());
    assert!(b.authorization_header().is_ok());
    first.assert_lock_available();
    b.shutdown().unwrap();
    second.assert_lock_available();
}

#[test]
fn shutdown_preserves_pipe_failure_and_reclaims_the_process() {
    let fixture = Fixture::compile("broken-input backend.jar");
    let (mut backend, _) =
        LocalBackendProcess::spawn(&fixture.java, &fixture.jar, &fixture.data_root()).unwrap();
    let failure = backend
        .shutdown()
        .expect_err("closed reader must reject shutdown write");
    assert!(failure.raw_os_error().is_some());
    assert!(backend.try_wait().unwrap().is_some());
    fixture.assert_lock_available();
    backend.shutdown().unwrap();
}

struct Fixture {
    java: PathBuf,
    jar: PathBuf,
    _directory: TestDirectory,
}

impl Fixture {
    fn data_root(&self) -> PathBuf {
        self._directory.path.join("应用 数据")
    }

    fn compile(name: &str) -> Self {
        let directory = TestDirectory::new();
        let java_home =
            PathBuf::from(std::env::var_os("JAVA_HOME").expect("JAVA_HOME must identify JDK 21"));
        let source =
            Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/LocalBackendFixture.java");
        let javac = Command::new(java_home.join("bin/javac.exe"))
            .args(["--release", "21", "-encoding", "UTF-8", "-d"])
            .arg(&directory.path)
            .arg(&source)
            .output()
            .expect("fixture javac");
        assert!(
            javac.status.success(),
            "fixture compilation: {}",
            String::from_utf8_lossy(&javac.stderr)
        );
        let jar = directory.path.join(name);
        let packaged = Command::new(java_home.join("bin/jar.exe"))
            .arg("--create")
            .arg("--file")
            .arg(&jar)
            .args(["--main-class", "LocalBackendFixture", "-C"])
            .arg(&directory.path)
            .arg("LocalBackendFixture.class")
            .output()
            .expect("fixture jar");
        assert!(
            packaged.status.success(),
            "fixture packaging: {}",
            String::from_utf8_lossy(&packaged.stderr)
        );
        Self {
            java: java_home.join("bin/java.exe"),
            jar,
            _directory: directory,
        }
    }

    fn await_report(&self) {
        let path = PathBuf::from(format!("{}.report", self.jar.display()));
        let deadline = Instant::now() + Duration::from_secs(10);
        let mut last_report = String::new();
        loop {
            if let Ok(report) = fs::read_to_string(&path) {
                if report == "frame=true\narguments=true\n" {
                    return;
                }
                // 写入与轮询并发，不把尚未写完的报告误判为协议失败。
                last_report = report;
            }
            assert!(
                Instant::now() < deadline,
                "fixture protocol report deadline: {last_report}"
            );
            thread::sleep(Duration::from_millis(20));
        }
    }

    fn open_lock(&self) -> File {
        let path = PathBuf::from(format!("{}.lock", self.jar.display()));
        OpenOptions::new()
            .read(true)
            .write(true)
            .open(path)
            .unwrap()
    }

    fn assert_lock_available(&self) {
        self.open_lock()
            .try_lock()
            .expect("exited process must release its resources");
    }
}

struct TestDirectory {
    parent: PathBuf,
    path: PathBuf,
}

impl TestDirectory {
    fn new() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let parent = std::env::temp_dir().canonicalize().unwrap();
        let timestamp = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let path = parent.join(format!(
            "linkssh-native-process-test-{}-{}-{}",
            std::process::id(),
            timestamp,
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir(&path).unwrap();
        Self { parent, path }
    }
}

impl Drop for TestDirectory {
    fn drop(&mut self) {
        // 仅删除本测试直接创建的、位于已解析临时根目录下的专用目录。
        if self.path.parent() == Some(self.parent.as_path())
            && self.path.file_name().is_some_and(|name| {
            name.to_string_lossy()
                .starts_with("linkssh-native-process-test-")
        })
        {
            if let Err(error) = fs::remove_dir_all(&self.path) {
                eprintln!("Native process fixture cleanup failed: {error}");
            }
        }
    }
}
