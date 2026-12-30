//! 本地 API 公开线格式；仅在 bundled-backend 下编译。
//! 与 Java 的对应定义通过共同合成样本校验，不在这里保存秘密。

pub(crate) const TOKEN_LENGTH: usize = 32;
pub(crate) const AUTHORIZATION_PREFIX: &str = "Bearer ";
pub(crate) const AUTHORIZATION_LENGTH: usize = AUTHORIZATION_PREFIX.len() + TOKEN_LENGTH * 2;

pub(crate) const MAGIC_LENGTH: usize = std::mem::size_of::<u32>();
pub(crate) const FRAME_HEADER_LENGTH: usize = MAGIC_LENGTH + std::mem::size_of::<u8>();

pub(crate) const STARTUP_MAGIC: &[u8; MAGIC_LENGTH] = b"LSAS";
pub(crate) const STARTUP_VERSION: u8 = 1;
pub(crate) const READY_MAGIC: &[u8; MAGIC_LENGTH] = b"LSRD";
pub(crate) const READY_VERSION: u8 = 1;
pub(crate) const READY_FRAME_LENGTH: usize = FRAME_HEADER_LENGTH + std::mem::size_of::<u16>();

const SHUTDOWN_MAGIC: &[u8; MAGIC_LENGTH] = b"LSSD";
const SHUTDOWN_VERSION: u8 = 1;
pub(crate) const SHUTDOWN_FRAME: [u8; FRAME_HEADER_LENGTH] = [
    SHUTDOWN_MAGIC[0],
    SHUTDOWN_MAGIC[1],
    SHUTDOWN_MAGIC[2],
    SHUTDOWN_MAGIC[3],
    SHUTDOWN_VERSION,
];
