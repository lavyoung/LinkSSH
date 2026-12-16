package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * 接收建立 SSH 会话的 HTTP 请求。
 *
 * <p>只指定已保存的主机配置，连接参数和凭据引用由后端读取。
 * 新会话标识由后端生成。</p>
 *
 * @param hostId 已保存的主机配置 UUID
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record ConnectSessionRequest(@NotNull UUID hostId) {
}
