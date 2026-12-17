package com.lavyoung.ai.linkssh.host;

import java.util.Objects;

/**
 * 描述建立 SSH 连接所需的完整安全目标。
 *
 * <p>除有效地址外，必须提供凭据引用和已经确认的主机指纹。
 * 尚未配置凭据或尚未确认服务器身份的主机配置不能直接组成该目标。</p>
 *
 * <p>该契约不包含密码、私钥正文，也不暴露具体 SSH 客户端类型。</p>
 *
 * @param hostId                     主机标识
 * @param hostname                   主机名、IPv4 地址或 IPv6 地址
 * @param port                       SSH 服务端口
 * @param username                   SSH 登录用户名
 * @param credentialReference        登录所需的凭据引用
 * @param expectedHostKeyFingerprint 连接时必须匹配的主机公钥指纹
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record SshConnectionTarget(
    HostId hostId,
    String hostname,
    int port,
    String username,
    CredentialReference credentialReference,
    SshHostKeyFingerprint expectedHostKeyFingerprint
) {

    /**
     * 创建具备完整安全信息的 SSH 连接目标。
     *
     * <p>地址规范化和格式规则统一交给 {@link SshEndpoint}，
     * 本契约继续强制要求主机身份、凭据引用和预期指纹。</p>
     *
     * @throws NullPointerException     当必需参数为 {@code null} 时抛出
     * @throws IllegalArgumentException 当主机名或用户名为空，
     *                                  或端口超出有效范围时抛出
     */
    public SshConnectionTarget {
        Objects.requireNonNull(hostId, "Host id must not be null");
        Objects.requireNonNull(
            credentialReference,
            "Credential reference must not be null"
        );
        Objects.requireNonNull(
            expectedHostKeyFingerprint,
            "Expected SSH host key fingerprint must not be null"
        );

        SshEndpoint endpoint = new SshEndpoint(hostname, port, username);
        hostname = endpoint.hostname();
        port = endpoint.port();
        username = endpoint.username();
    }
}
