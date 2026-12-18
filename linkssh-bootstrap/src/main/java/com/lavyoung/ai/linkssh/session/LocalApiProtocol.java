package com.lavyoung.ai.linkssh.session;

/**
 * 集中定义 Java 与桌面父进程之间的本地 API 协议。
 *
 * <p>仅包含公开线格式，不保存令牌正文。三类帧按大端序传输，
 * 版本独立演进；Rust 对应定义通过共同的合成协议样本校验。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
final class LocalApiProtocol {

    static final int TOKEN_LENGTH = 32;
    static final int TOKEN_HEX_LENGTH = TOKEN_LENGTH * 2;
    static final String AUTHENTICATION_SCHEME = "Bearer";
    static final String AUTHORIZATION_PREFIX = AUTHENTICATION_SCHEME + " ";
    static final int AUTHORIZATION_LENGTH = AUTHORIZATION_PREFIX.length() + TOKEN_HEX_LENGTH;

    /**
     * 四字节 ASCII 标识 LSAS，后接版本及随机令牌。
     */
    static final int STARTUP_MAGIC = 0x4C534153;
    static final int STARTUP_VERSION = 1;

    /**
     * 四字节 ASCII 标识 LSRD，后接版本及无符号端口。
     */
    static final int READY_MAGIC = 0x4C535244;
    static final int READY_VERSION = 1;

    /**
     * 四字节 ASCII 标识 LSSD，后接关闭帧版本。
     */
    static final int SHUTDOWN_MAGIC = 0x4C535344;
    static final int SHUTDOWN_VERSION = 1;
    static final int SHUTDOWN_FRAME_LENGTH = Integer.BYTES + Byte.BYTES;

    private LocalApiProtocol() {
    }
}
