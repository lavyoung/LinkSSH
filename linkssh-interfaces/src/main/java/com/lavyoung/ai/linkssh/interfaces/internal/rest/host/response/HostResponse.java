package com.lavyoung.ai.linkssh.interfaces.internal.rest.host.response;

import com.lavyoung.ai.linkssh.host.HostManagement;

import java.util.UUID;

/**
 * 表示通过 HTTP 返回的主机配置信息。
 *
 * <p>只包含普通连接配置和派生准备状态，不包含凭据正文。
 * 运行中的 SSH 会话状态通过会话接口单独查询。</p>
 *
 * @param hostId               主机配置标识
 * @param displayName          主机显示名称
 * @param hostname             主机名或 IP 地址
 * @param port                 SSH 服务端口
 * @param username             SSH 登录用户名
 * @param credentialConfigured 是否已经关联凭据
 * @param hostKeyTrusted       是否已确认服务器身份
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record HostResponse(
    UUID hostId,
    String displayName,
    String hostname,
    int port,
    String username,
    boolean credentialConfigured,
    boolean hostKeyTrusted
) {

    /**
     * 将公开应用查询结果转换为 HTTP 响应。
     *
     * @param details 应用用例返回的主机详情
     * @return 不包含凭据正文的 HTTP 响应
     */
    public static HostResponse from(HostManagement.Details details) {
        return new HostResponse(
            details.hostId().value(),
            details.displayName(),
            details.endpoint().hostname(),
            details.endpoint().port(),
            details.endpoint().username(),
            details.credentialConfigured(),
            details.hostKeyTrusted()
        );
    }
}
