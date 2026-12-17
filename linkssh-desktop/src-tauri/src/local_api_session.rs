use std::io;
use std::io::Write;
use zeroize::Zeroizing;

/// 本地 API 启动令牌的固定字节长度。
const TOKEN_LENGTH: usize = 32;

/// 与 Java 启动帧解析器一致的协议标识。
const STARTUP_MAGIC: &[u8; 4] = b"LSAS";

/// 当前支持的启动帧版本。
const STARTUP_VERSION: u8 = 1;

/// 持有一次本地 API 会话使用的启动令牌。
///
/// 该对象属于 Tauri 原生启动设施，不直接暴露给前端。
/// 不派生 Debug、Clone 或 Serialize，避免意外输出或复制令牌。
///
/// 对象正常销毁时清理所持缓冲区，不保证消除所有历史副本，
/// 也不保证进程异常终止时执行清理。
pub(crate) struct LocalApiSessionToken {
    /// 用于后端初始化及后续本地 API 认证的随机令牌。
    token: Zeroizing<[u8; TOKEN_LENGTH]>,
    /// 是否已经尝试发送启动帧，防止部分写入后重复发送。
    startup_attempted: bool,
}

impl LocalApiSessionToken {
    /// 从操作系统随机源生成本地 API 启动令牌。
    ///
    /// 随机源不可用时直接失败，不生成替代令牌。
    ///
    /// # Errors
    ///
    /// 随机源失败时返回保留原始错误的 I/O 错误。
    pub(crate) fn generate() -> io::Result<Self> {
        let mut token = Zeroizing::new([0u8; TOKEN_LENGTH]);

        getrandom::fill(&mut token[..]).map_err(io::Error::other)?;

        Ok(Self {
            token,
            startup_attempted: false,
        })
    }

    /// 向受控启动通道发送一帧初始化数据。
    ///
    /// 帧格式为四字节 LSAS、一字节版本及三十二字节令牌。
    /// writer 应由后端进程所有者提供，通常为子进程标准输入。
    /// 本方法不关闭通道，也不启动或终止子进程。
    ///
    /// 每个对象只允许一次发送尝试。部分写入失败后，
    /// 调用方必须终止该次启动并释放对象，不能在原通道重试。
    ///
    /// # Errors
    ///
    /// 重复发送返回 InvalidInput；写入或刷新失败时传播原始错误。
    pub(crate) fn send_startup_frame(&mut self, writer: &mut impl Write) -> io::Result<()> {
        if self.startup_attempted {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Local API startup frame was already attempted",
            ));
        }

        self.startup_attempted = true;

        writer.write_all(STARTUP_MAGIC)?;
        writer.write_all(&[STARTUP_VERSION])?;
        writer.write_all(&self.token[..])?;
        writer.flush()
    }
}
