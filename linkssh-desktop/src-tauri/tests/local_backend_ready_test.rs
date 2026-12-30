#![cfg(feature = "bundled-backend")]

#[path = "../src/local_api_protocol.rs"]
#[allow(dead_code)]
mod local_api_protocol;

#[path = "../src/local_backend_ready.rs"]
mod local_backend_ready;

use local_backend_ready::receive_ready_address;
use std::fs;
use std::io;
use std::net::{Ipv4Addr, SocketAddrV4};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

#[test]
fn receives_unsigned_ports_without_waiting_for_eof() {
    let fixture = Fixture::compile();
    for port in [1, 8081, 32768, 65535] {
        let mut process = fixture.start("valid", port);
        let output = process.0.stdout.take().unwrap();
        let address =
            receive_ready_address(output, Instant::now() + Duration::from_secs(10)).unwrap();
        assert_eq!(address, SocketAddrV4::new(Ipv4Addr::LOCALHOST, port));
        assert!(
            process.0.try_wait().unwrap().is_none(),
            "reader must not wait for EOF"
        );
    }
}

#[test]
fn assembles_frame_from_separate_pipe_writes() {
    let fixture = Fixture::compile();
    let mut process = fixture.start("chunks", 49152);
    let address = receive_ready_address(
        process.0.stdout.take().unwrap(),
        Instant::now() + Duration::from_secs(10),
    )
        .unwrap();
    assert_eq!(address, SocketAddrV4::new(Ipv4Addr::LOCALHOST, 49152));
}

#[test]
fn rejects_wrong_magic_version_zero_port_and_text_without_scanning() {
    let fixture = Fixture::compile();
    for (mode, port) in [
        ("bad-magic", 8081),
        ("bad-version", 8081),
        ("valid", 0),
        ("noise", 8081),
    ] {
        let mut process = fixture.start(mode, port);
        let error = receive_ready_address(
            process.0.stdout.take().unwrap(),
            Instant::now() + Duration::from_secs(10),
        )
            .unwrap_err();
        assert_eq!(error.kind(), io::ErrorKind::InvalidData);
        assert!(!error.to_string().contains("noise!!"));
    }
}

#[test]
fn propagates_early_eof_at_every_truncated_frame_length() {
    let fixture = Fixture::compile();
    for length in 0..7 {
        let mut process = fixture.start("truncated", length);
        let error = receive_ready_address(
            process.0.stdout.take().unwrap(),
            Instant::now() + Duration::from_secs(10),
        )
            .unwrap_err();
        assert_eq!(error.kind(), io::ErrorKind::UnexpectedEof);
    }
}

#[test]
fn returns_on_deadline_while_process_and_pipe_are_still_open() {
    let fixture = Fixture::compile();
    let mut process = fixture.start("blocked", 0);
    let started = Instant::now();
    let error = receive_ready_address(
        process.0.stdout.take().unwrap(),
        started + Duration::from_millis(150),
    )
        .unwrap_err();
    assert_eq!(error.kind(), io::ErrorKind::TimedOut);
    assert!(started.elapsed() < Duration::from_secs(3));
    assert!(process.0.try_wait().unwrap().is_none());
    // 所有者销毁时回收进程，使仍可能阻塞的读取线程获得 EOF。
}

#[test]
fn rejects_expired_or_excessive_deadline_without_waiting_for_output() {
    let fixture = Fixture::compile();
    for (offset, expected) in [
        (Duration::ZERO, io::ErrorKind::TimedOut),
        (Duration::from_secs(31), io::ErrorKind::InvalidInput),
    ] {
        let mut process = fixture.start("blocked", 0);
        let error =
            receive_ready_address(process.0.stdout.take().unwrap(), Instant::now() + offset)
                .unwrap_err();
        assert_eq!(error.kind(), expected);
    }
}

#[test]
fn does_not_deliver_a_frame_produced_after_the_receiver_timed_out() {
    let fixture = Fixture::compile();
    let mut process = fixture.start("late", 8081);
    let error = receive_ready_address(
        process.0.stdout.take().unwrap(),
        Instant::now() + Duration::from_millis(80),
    )
        .unwrap_err();
    assert_eq!(error.kind(), io::ErrorKind::TimedOut);
    let deadline = Instant::now() + Duration::from_secs(10);
    loop {
        if let Some(status) = process.0.try_wait().unwrap() {
            assert!(status.success());
            break;
        }
        assert!(
            Instant::now() < deadline,
            "late fixture must exit after writing its frame"
        );
        thread::sleep(Duration::from_millis(20));
    }
}

struct OwnedChild(Child);

impl Drop for OwnedChild {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

struct Fixture {
    parent: PathBuf,
    root: PathBuf,
    java_home: PathBuf,
    jar: PathBuf,
}

impl Fixture {
    fn compile() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let parent = dunce::canonicalize(std::env::temp_dir()).unwrap();
        let timestamp = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let root = parent.join(format!(
            "linkssh-ready-test-{}-{}-{}",
            std::process::id(),
            timestamp,
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir(&root).unwrap();
        let java_home =
            PathBuf::from(std::env::var_os("JAVA_HOME").expect("JAVA_HOME must identify JDK 21"));
        let jar = root.join("ready fixture.jar");
        let fixture = Self {
            parent,
            root,
            java_home,
            jar,
        };
        let source = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("tests/fixtures/LocalBackendReadyFixture.java");
        let compiled = Command::new(fixture.executable("javac"))
            .args(["--release", "21", "-encoding", "UTF-8", "-d"])
            .arg(&fixture.root)
            .arg(source)
            .output()
            .expect("fixture javac");
        assert!(
            compiled.status.success(),
            "fixture compilation: {}",
            String::from_utf8_lossy(&compiled.stderr)
        );
        let packaged = Command::new(fixture.executable("jar"))
            .arg("--create")
            .arg("--file")
            .arg(&fixture.jar)
            .args(["--main-class", "LocalBackendReadyFixture", "-C"])
            .arg(&fixture.root)
            .arg("LocalBackendReadyFixture.class")
            .output()
            .expect("fixture jar");
        assert!(
            packaged.status.success(),
            "fixture packaging: {}",
            String::from_utf8_lossy(&packaged.stderr)
        );
        fixture
    }

    fn executable(&self, name: &str) -> PathBuf {
        self.java_home.join("bin").join(if cfg!(windows) {
            format!("{name}.exe")
        } else {
            name.to_owned()
        })
    }

    fn start(&self, mode: &str, value: u16) -> OwnedChild {
        let mut command = Command::new(self.executable("java"));
        command
            .arg("-jar")
            .arg(&self.jar)
            .arg(mode)
            .arg(value.to_string())
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            command.creation_flags(0x08000000);
        }
        OwnedChild(command.spawn().expect("fixture process"))
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        if self.root.parent() == Some(self.parent.as_path())
            && self
            .root
            .file_name()
            .is_some_and(|name| name.to_string_lossy().starts_with("linkssh-ready-test-"))
        {
            if let Err(error) = fs::remove_dir_all(&self.root) {
                eprintln!("Ready fixture cleanup failed: {error}");
            }
        }
    }
}
