package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.response;

import java.util.UUID;

/**
 * 表示当前进程中 SSH 会话的状态。
 *
 * <p>仅包含会话标识和状态，不包含凭据、底层客户端或通道信息。</p>
 *
 * @param sessionId SSH 会话标识
 * @param status 会话状态名称，例如 CONNECTED、CONNECTING 或 FAILED
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record SessionStatusResponse(UUID sessionId, String status) {
}
