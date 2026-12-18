package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * 接收用户明确确认服务器身份的 HTTP 请求。
 *
 * <p>只接收后端签发的确认标识。主机标识由请求路径提供，
 * 调用者会话由认证入口提供，可信指纹由后端确认记录读取。</p>
 *
 * @param confirmationId 用户当前确认的后端探测记录标识
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record ConfirmHostKeyRequest(@NotNull UUID confirmationId) {

    /**
     * 避免默认文本表示输出确认标识。
     *
     * @return 不包含确认标识的固定描述
     */
    @Override
    public String toString() {
        return "ConfirmHostKeyRequest[redacted]";
    }
}
