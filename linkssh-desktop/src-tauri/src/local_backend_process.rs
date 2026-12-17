use crate::local_api_session::LocalApiSessionToken;
use std::io;
use std::path::Path;
use std::process::{Child, Command, ExitStatus, Stdio};

/// Windows 后台进程创建标志，避免弹出额外控制台窗口。
#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x08000000;

/// 持有当前本地 Java 后端进程及其会话令牌。
///
/// 该对象只管理自己创建的子进程。
/// 初始化失败或对象正常销毁时，尝试终止并回收该进程。
///
/// 创建成功仅表示进程已创建且启动帧已发送，
/// 不代表 Spring Boot 或 HTTP 服务已经就绪。
pub(crate) struct LocalBackendProcess {
    /// 当前实例创建的 Java 子进程。
    child: Child,

    /// 与该次后端启动绑定的本地 API 会话令牌。
    session_token: LocalApiSessionToken,
}

impl LocalBackendProcess {
    /// 创建本地 Java 后端，并立即发送初始化帧。
    ///
    /// java_executable 为可信原生配置提供的 Java 可执行文件；
    /// backend_jar 为当前应用的后端制品。
    /// 两个路径均不接受前端任意指定。
    ///
    /// 后端显式使用 local-windows 配置，只监听 IPv4 环回地址，
    /// 由操作系统分配实际端口。
    ///
    /// # Errors
    ///
    /// 路径解析、随机源、进程创建或启动帧发送失败时，
    /// 返回原始 I/O 错误。已创建的进程由对象销毁逻辑回收。
    pub(crate) fn spawn(java_executable: &Path, backend_jar: &Path) -> io::Result<Self> {
        // 避免 Windows verbatim 路径前缀影响本环境 JDK 的 JAR 主类加载。
        let java_executable = dunce::canonicalize(java_executable)?;
        let backend_jar = dunce::canonicalize(backend_jar)?;

        if !java_executable.is_file() || !backend_jar.is_file() {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Java executable and backend JAR must be files",
            ));
        }

        let session_token = LocalApiSessionToken::generate()?;

        let mut command = Command::new(java_executable);
        command
            .arg("-jar")
            .arg(backend_jar)
            .arg("--spring.profiles.active=local-windows")
            .arg("--server.address=127.0.0.1")
            .arg("--server.port=0")
            .stdin(Stdio::piped())
            .stdout(Stdio::inherit())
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

        Ok(backend)
    }

    /// 返回当前子进程的操作系统进程编号。
    ///
    /// 编号仅用于诊断关联，不能证明服务已经就绪。
    pub(crate) fn id(&self) -> u32 {
        self.child.id()
    }

    /// 不阻塞地查询子进程是否已经退出。
    ///
    /// 返回 None 表示进程尚未退出，
    /// 返回 Some 表示已取得退出状态并完成回收。
    ///
    /// # Errors
    ///
    /// 操作系统无法查询进程状态时返回原始错误。
    pub(crate) fn try_wait(&mut self) -> io::Result<Option<ExitStatus>> {
        self.child.try_wait()
    }

    /// 强制终止并回收当前子进程。
    ///
    /// 用于初始化失败或最终清理。
    /// 应用正常退出的优雅关闭协议将在后续接入。
    ///
    /// # Errors
    ///
    /// 查询、终止或等待进程失败时返回原始 I/O 错误。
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
