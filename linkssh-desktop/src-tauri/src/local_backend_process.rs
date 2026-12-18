use crate::local_api_session::LocalApiSessionToken;
use crate::local_backend_ready::receive_ready_address;
use std::io;
use std::net::SocketAddrV4;
use std::path::Path;
use std::process::{Child, Command, ExitStatus, Stdio};
use std::time::{Duration, Instant};

/// 本地后端初始化的总等待预算。
const STARTUP_TIMEOUT: Duration = Duration::from_secs(30);

/// Windows 后台进程创建标志。
#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x08000000;

/// 持有当前一体包创建的 Java 后端及其认证令牌。
///
/// 初始化失败或对象正常销毁时，尝试终止并回收该进程。
/// 本模块仅在 bundled-backend feature 下编译。
pub(crate) struct LocalBackendProcess {
    /// 当前实例创建并负责回收的 Java 子进程。
    child: Child,

    /// 与本次后端启动绑定的本地 API 会话令牌。
    session_token: LocalApiSessionToken,
}

impl LocalBackendProcess {
    /// 启动本地后端，发送令牌并等待就绪通知。
    ///
    /// java_executable 和 backend_jar 来自可信原生装配，
    /// 不接受前端任意指定。
    ///
    /// 返回进程所有者及本次就绪通知报告的环回地址。
    /// 返回前检查进程尚未退出，但不保证后续持续存活，
    /// 也不代替 HTTP 认证验证。
    ///
    /// # Errors
    ///
    /// 路径、随机源、进程创建、启动帧或就绪读取失败时，
    /// 保留并传播原始 I/O 错误。
    /// 超时返回 TimedOut，返回前已退出返回 ConnectionAborted。
    /// 已创建的进程由对象销毁逻辑回收。
    pub(crate) fn spawn(
        java_executable: &Path,
        backend_jar: &Path,
    ) -> io::Result<(Self, SocketAddrV4)> {
        let deadline = Instant::now() + STARTUP_TIMEOUT;

        // 避免 Windows verbatim 路径影响 JAR 主类加载。
        let java_executable = dunce::canonicalize(java_executable)?;
        let backend_jar = dunce::canonicalize(backend_jar)?;

        if !java_executable.is_file() || !backend_jar.is_file() {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Java executable and backend JAR must be files",
            ));
        }

        let session_token = LocalApiSessionToken::generate()?;
        check_startup_deadline(deadline)?;

        let mut command = Command::new(java_executable);
        command
            .arg("-jar")
            .arg(backend_jar)
            .arg("--spring.profiles.active=local-windows")
            .arg("--server.address=127.0.0.1")
            .arg("--server.port=0")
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

        {
            let mut input = backend.child.stdin.take().ok_or_else(|| {
                io::Error::new(
                    io::ErrorKind::BrokenPipe,
                    "Local backend standard input is unavailable",
                )
            })?;

            backend.session_token.send_startup_frame(&mut input)?;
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

    /// 返回当前子进程编号，仅用于诊断关联。
    pub(crate) fn id(&self) -> u32 {
        self.child.id()
    }

    /// 不阻塞地查询子进程退出状态。
    ///
    /// None 表示尚未退出，Some 表示已取得退出状态。
    ///
    /// # Errors
    ///
    /// 无法查询进程状态时返回原始 I/O 错误。
    pub(crate) fn try_wait(&mut self) -> io::Result<Option<ExitStatus>> {
        self.child.try_wait()
    }

    /// 强制终止并回收当前子进程。
    ///
    /// 用于初始化失败或最终清理。
    /// 正常退出的优雅关闭协议后续接入。
    ///
    /// # Errors
    ///
    /// 查询、终止或等待失败时返回原始 I/O 错误。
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
