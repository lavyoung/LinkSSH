package com.lavyoung.ai.linkssh.execution;

import java.util.Objects;
import java.util.UUID;

/**
 * 标识一次交互终端生命周期，独立于承载它的 SSH 连接。
 *
 * <p>关闭终端后重新打开时生成新标识，旧请求不得操作新终端。
 * 标识只用于资源定位，不能代替调用者身份和会话归属校验。</p>
 *
 * @param value 终端的全局唯一标识
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record SshTerminalId(UUID value) {

    /**
     * 创建终端标识。
     *
     * @throws NullPointerException 当标识值为 {@code null} 时抛出
     */
    public SshTerminalId {
        Objects.requireNonNull(value, "SSH terminal id must not be null");
    }

    /**
     * 为新打开的终端生成独立标识。
     *
     * @return 新终端标识
     */
    public static SshTerminalId newId() {
        return new SshTerminalId(UUID.randomUUID());
    }
}
