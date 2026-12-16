package com.lavyoung.ai.linkssh.interfaces.internal.rest.host.response;

import com.lavyoung.ai.linkssh.host.HostManagement;

import java.util.UUID;

/**
 * 表示通过 HTTP 返回的主机配置信息。
 *
 * <p>只包含连接配置、凭据引用和预期主机指纹，不包含凭据正文。
 * 运行中的 SSH 会话状态通过会话接口单独查询。</p>
 *
 * @param hostId                     主机配置标识
 * @param displayName                主机显示名称
 * @param hostname                   主机名或 IP 地址
 * @param port                       SSH 服务端口
 * @param username                   SSH 登录用户名
 * @param credentialReference        凭据存储中的引用标识
 * @param expectedHostKeyFingerprint 连接时必须匹配的主机公钥指纹
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record HostResponse(
    UUID hostId,
    String displayName,
    String hostname,
    int port,
    String username,
    UUID credentialReference,
    String expectedHostKeyFingerprint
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
            details.hostname(),
            details.port(),
            details.username(),
            details.credentialReference().value(),
            details.expectedHostKeyFingerprint().value()
        );
    }
}
