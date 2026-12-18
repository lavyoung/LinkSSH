use std::fmt::Write as _;
use std::io::{self, Write};
use zeroize::Zeroizing;

/// 本地 API 启动令牌的固定字节长度。
const TOKEN_LENGTH: usize = 32;

/// 与 Java 启动帧解析器一致的协议标识。
const STARTUP_MAGIC: &[u8; 4] = b"LSAS";

/// 当前启动帧版本。
const STARTUP_VERSION: u8 = 1;

/// Bearer 前缀与六十四位十六进制正文的总长度。
const AUTHORIZATION_LENGTH: usize = 7 + TOKEN_LENGTH * 2;

/// 持有一次本地 API 会话使用的启动令牌。
///
/// 不派生 Debug、Clone 或 Serialize，避免意外输出或复制。
/// 正常销毁时清理所持缓冲区，不保证消除全部历史副本，
/// 也不保证进程异常终止时执行清理。
pub(crate) struct LocalApiSessionToken {
    /// 与本次后端启动绑定的随机令牌。
    token: Zeroizing<[u8; TOKEN_LENGTH]>,

    /// 是否已尝试发送，防止部分写入后重复发送。
    startup_attempted: bool,
}

impl LocalApiSessionToken {
    /// 从操作系统随机源生成启动令牌。
    ///
    /// # Errors
    ///
    /// 随机源失败时返回保留原始原因的 I/O 错误。
    pub(crate) fn generate() -> io::Result<Self> {
        let mut token = Zeroizing::new([0u8; TOKEN_LENGTH]);

        getrandom::fill(&mut token[..]).map_err(io::Error::other)?;

        Ok(Self {
            token,
            startup_attempted: false,
        })
    }

    /// 向受控启动通道发送一次初始化帧。
    ///
    /// 本方法不关闭通道。发送失败后，调用方必须终止本次启动，
    /// 不得在同一通道重新发送整个帧。
    ///
    /// # Errors
    ///
    /// 重复发送返回 InvalidInput；
    /// 写入或刷新失败时传播原始错误。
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

    /// 构造本次本地会话的 HTTP Authorization 请求头值。
    ///
    /// 返回 Bearer 前缀及六十四位小写十六进制正文。
    /// 临时缓冲区正常销毁时清理，不允许记录或持久化。
    ///
    /// 本方法不判断后端是否就绪或令牌是否过期；
    /// 调用方必须将请求绑定到对应的受控本地实例。
    pub(crate) fn authorization_header(&self) -> Zeroizing<String> {
        let mut header = Zeroizing::new(String::with_capacity(AUTHORIZATION_LENGTH));

        header.push_str("Bearer ");

        for byte in self.token.iter() {
            write!(&mut *header, "{byte:02x}").expect("Writing to an in-memory string cannot fail");
        }

        header
    }
}
