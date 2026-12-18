use crate::local_api_session::LocalApiSessionToken;
use crate::local_backend_ready::receive_ready_address;
use std::ffi::OsString;
use std::io::{self, Write};
use std::net::SocketAddrV4;
use std::path::Path;
use std::process::{Child, Command, ExitStatus, Stdio};
use std::thread;
use std::time::{Duration, Instant};
use zeroize::Zeroizing;

/// 本地后端初始化的总等待预算。
const STARTUP_TIMEOUT: Duration = Duration::from_secs(30);

/// 正常关闭时等待 Java 释放资源的最长时间。
const SHUTDOWN_TIMEOUT: Duration = Duration::from_secs(10);

/// 查询退出状态的间隔。
const EXIT_POLL_INTERVAL: Duration = Duration::from_millis(50);

/// 与 Java 读取器一致的关闭帧：LSSD + version=1。
const SHUTDOWN_FRAME: &[u8; 5] = b"LSSD\x01";

/// Windows 后台进程创建标志。
#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x08000000;

/// 持有一体包创建的 Java 后端及其认证令牌。
///
/// Child 同时持有受控 stdin 写端。
/// 本模块仅在 bundled-backend feature 下编译。
pub(crate) struct LocalBackendProcess {
    /// 当前实例拥有的 Java 子进程。
    child: Child,

    /// 与本次后端启动绑定的认证令牌。
    session_token: LocalApiSessionToken,
}

impl LocalBackendProcess {
    /// 启动后端，发送初始化帧并等待就绪通知。
    ///
    /// Java/JAR 路径由可信原生组合根提供。
    /// application_data_directory 必须为绝对路径。
    ///
    /// 启动成功后保留 stdin，供后续关闭协议使用。
    ///
    /// # Errors
    ///
    /// 路径、目录、进程和协议故障传播原始 I/O 错误。
    /// 超时返回 TimedOut，提前退出返回 ConnectionAborted。
    /// 初始化失败时由所有权对象回收子进程。
    pub(crate) fn spawn(
        java_executable: &Path,
        backend_jar: &Path,
        application_data_directory: &Path,
    ) -> io::Result<(Self, SocketAddrV4)> {
        let deadline = Instant::now() + STARTUP_TIMEOUT;

        if !application_data_directory.is_absolute() {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Application data directory must be absolute",
            ));
        }

        let java_executable = dunce::canonicalize(java_executable)?;
        let backend_jar = dunce::canonicalize(backend_jar)?;

        if !java_executable.is_file() || !backend_jar.is_file() {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Java executable and backend JAR must be files",
            ));
        }

        std::fs::create_dir_all(application_data_directory)?;
        let data_root = dunce::canonicalize(application_data_directory)?;

        let mut storage_argument = OsString::from("--linkssh.storage.directory=");
        storage_argument.push(data_root.join("data"));

        let mut credentials_argument = OsString::from("--linkssh.credentials.directory=");
        credentials_argument.push(data_root.join("credentials"));

        let session_token = LocalApiSessionToken::generate()?;
        check_startup_deadline(deadline)?;

        let mut command = Command::new(java_executable);
        command
            .arg("-jar")
            .arg(backend_jar)
            .arg("--spring.profiles.active=local-windows")
            .arg("--server.address=127.0.0.1")
            .arg("--server.port=0")
            .arg(storage_argument)
            .arg(credentials_argument)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit());

        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            command.creation_flags(CREATE_NO_WINDOW);
        }

        let child = command.spawn()?;
        let mut backend = Self {
            child,
            session_token,
        };

        // 借用写端发送启动帧，发送完成后仍由 Child 持有它。
        {
            let input = backend.child.stdin.as_mut().ok_or_else(|| {
                io::Error::new(
                    io::ErrorKind::BrokenPipe,
                    "Local backend standard input is unavailable",
                )
            })?;

            backend.session_token.send_startup_frame(input)?;
        }

        let output = backend.child.stdout.take().ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::BrokenPipe,
                "Local backend standard output is unavailable",
            )
        })?;

        let address = receive_ready_address(output, deadline)?;

        if backend.child.try_wait()?.is_some() {
            return Err(io::Error::new(
                io::ErrorKind::ConnectionAborted,
                "Local backend exited during startup",
            ));
        }

        check_startup_deadline(deadline)?;

        Ok((backend, address))
    }

    /// 为仍在运行的本地后端构造临时认证请求头。
    ///
    /// 调用方必须将请求绑定到当前实例的本地地址。
    /// 进程存活不代表令牌未过期，最终由 Java 校验。
    ///
    /// # Errors
    ///
    /// 已退出返回 ConnectionAborted；
    /// 查询状态失败时传播原始 I/O 错误。
    pub(crate) fn authorization_header(&mut self) -> io::Result<Zeroizing<String>> {
        if self.child.try_wait()?.is_some() {
            return Err(io::Error::new(
                io::ErrorKind::ConnectionAborted,
                "Local backend is no longer running",
            ));
        }

        Ok(self.session_token.authorization_header())
    }

    /// 返回所属子进程编号，仅用于诊断关联。
    pub(crate) fn id(&self) -> u32 {
        self.child.id()
    }

    /// 不阻塞地查询子进程退出状态。
    ///
    /// # Errors
    ///
    /// 查询失败时传播原始 I/O 错误。
    pub(crate) fn try_wait(&mut self) -> io::Result<Option<ExitStatus>> {
        self.child.try_wait()
    }

    /// 请求正常关闭，超时后强制回收。
    ///
    /// 取走 stdin 写端，发送一次关闭帧并关闭管道。
    /// 不重发可能已经部分写入的帧。
    ///
    /// 已退出时重复调用直接成功。
    ///
    /// # Errors
    ///
    /// 写入失败时保留原始错误，并尝试强制回收。
    /// 查询或回收失败时传播对应 I/O 错误。
    pub(crate) fn shutdown(&mut self) -> io::Result<()> {
        if self.child.try_wait()?.is_some() {
            drop(self.child.stdin.take());
            return Ok(());
        }

        let deadline = Instant::now() + SHUTDOWN_TIMEOUT;

        let sent = match self.child.stdin.take() {
            Some(mut input) => input.write_all(SHUTDOWN_FRAME).and_then(|()| input.flush()),
            None => Err(io::Error::new(
                io::ErrorKind::BrokenPipe,
                "Local backend shutdown input is unavailable",
            )),
        };

        // input 已离开作用域，写端在成功和失败路径都会关闭。
        if let Err(failure) = sent {
            if let Err(cleanup_failure) = self.stop() {
                eprintln!(
                    "Local backend cleanup after shutdown write failure failed: {cleanup_failure}"
                );
            }
            return Err(failure);
        }

        loop {
            if self.child.try_wait()?.is_some() {
                return Ok(());
            }

            let now = Instant::now();
            if now >= deadline {
                eprintln!("Local backend shutdown timed out; forcing process cleanup");
                return self.stop();
            }

            thread::sleep(EXIT_POLL_INTERVAL.min(deadline - now));
        }
    }

    /// 强制终止并回收所属子进程。
    ///
    /// 用于初始化失败或正常关闭失败后的兜底。
    ///
    /// # Errors
    ///
    /// 查询、终止或等待失败时传播原始 I/O 错误。
    pub(crate) fn stop(&mut self) -> io::Result<()> {
        if self.child.try_wait()?.is_some() {
            return Ok(());
        }

        self.child.kill()?;
        self.child.wait()?;

        Ok(())
    }
}

impl Drop for LocalBackendProcess {
    fn drop(&mut self) {
        if let Err(error) = self.stop() {
            eprintln!("Local backend process cleanup failed: {error}");
        }
    }
}

/// 检查所有启动阶段共享的截止时间。
fn check_startup_deadline(deadline: Instant) -> io::Result<()> {
    if Instant::now() >= deadline {
        return Err(io::Error::new(
            io::ErrorKind::TimedOut,
            "Local backend startup deadline expired",
        ));
    }

    Ok(())
}
