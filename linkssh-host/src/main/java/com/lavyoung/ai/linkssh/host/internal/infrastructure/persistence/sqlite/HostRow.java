package com.lavyoung.ai.linkssh.host.internal.infrastructure.persistence.sqlite;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import com.lavyoung.ai.linkssh.host.internal.domain.HostKeyTrust;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示主机配置的 SQLite 持久化行，仅属于本持久化适配器。
 *
 * @param id                  主机 UUID 文本
 * @param displayName         显示名称
 * @param hostname            主机地址
 * @param port                SSH 端口
 * @param username            登录用户名
 * @param credentialReference 凭据 UUID 文本，未配置时为空
 * @param hostKeyAlgorithm    已确认密钥类型，未信任时为空
 * @param hostKeyFingerprint  已确认指纹，未信任时为空
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
record HostRow(
    String id,
    String displayName,
    String hostname,
    int port,
    String username,
    String credentialReference,
    String hostKeyAlgorithm,
    String hostKeyFingerprint
) {

    /**
     * 将配置状态转换为持久化行，不要求连接条件齐备。
     *
     * @param host 主机聚合
     * @return 持久化行
     * @throws NullPointerException 当主机为空时抛出
     */
    static HostRow fromDomain(Host host) {
        Objects.requireNonNull(host, "Host must not be null");

        return new HostRow(
            host.id().value().toString(),
            host.displayName().value(),
            host.endpoint().hostname(),
            host.endpoint().port(),
            host.endpoint().username(),
            host.credentialReference()
                .map(reference -> reference.value().toString())
                .orElse(null),
            host.hostKeyTrust()
                .map(HostKeyTrust::getKeyAlgorithm)
                .orElse(null),
            host.hostKeyTrust()
                .map(trust -> trust.getFingerprint().value())
                .orElse(null)
        );
    }

    /**
     * 将持久化行还原为领域状态。
     *
     * @return 主机聚合
     * @throws IllegalArgumentException 当数据或信任记录不完整时抛出
     * @throws NullPointerException     当必需字段为空时抛出
     */
    Host toDomain() {
        SshEndpoint endpoint = new SshEndpoint(hostname, port, username);
        CredentialReference reference = credentialReference == null
            ? null
            : new CredentialReference(UUID.fromString(credentialReference));

        if ((hostKeyAlgorithm == null) != (hostKeyFingerprint == null)) {
            throw new IllegalArgumentException("Stored host key trust must contain both algorithm and fingerprint");
        }

        HostKeyTrust trust = hostKeyFingerprint == null
            ? null
            : HostKeyTrust.confirmedFor(
            endpoint,
            hostKeyAlgorithm,
            new SshHostKeyFingerprint(hostKeyFingerprint)
        );

        return Host.reconstitute(
            new HostId(UUID.fromString(id)),
            displayName,
            endpoint,
            reference,
            trust
        );
    }
}
