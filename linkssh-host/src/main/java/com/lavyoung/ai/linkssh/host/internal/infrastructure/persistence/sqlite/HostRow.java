package com.lavyoung.ai.linkssh.host.internal.infrastructure.persistence.sqlite;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示 hosts 表中的一行持久化数据。
 *
 * <p>该类型只属于 SQLite 适配器，负责数据库字段和 Host 聚合之间的转换。
 * 它不是领域实体，也不能暴露到应用层或模块公开 API。</p>
 *
 * @param id                  主机标识文本
 * @param displayName         主机显示名称
 * @param hostname            SSH 主机名或地址
 * @param port                SSH 服务端口
 * @param username            SSH 登录用户名
 * @param credentialReference 凭据引用标识文本
 * @param hostKeyFingerprint  预期的 SSH 主机公钥指纹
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
    String hostKeyFingerprint
) {

    /**
     * 根据 Host 聚合创建持久化行。
     *
     * @param host 需要持久化的 Host 聚合
     * @return 对应的持久化行
     * @throws NullPointerException 当 Host 聚合为 {@code null} 时抛出
     */
    static HostRow fromDomain(Host host) {
        Objects.requireNonNull(host, "Host must not be null");
        SshConnectionTarget target = host.connectionTarget();
        return new HostRow(
            host.id().value().toString(),
            host.displayName().value(),
            target.hostname(),
            target.port(),
            target.username(),
            target.credentialReference().value().toString(),
            target.expectedHostKeyFingerprint().value()
        );
    }

    /**
     * 将持久化行重新组成 Host 聚合。
     *
     * <p>转换过程调用领域类型构造器和 {@link Host#reconstitute}，因此损坏的
     * 数据库数据不能绕过 UUID、端口和主机指纹等领域校验。</p>
     *
     * @return 重新组成的 Host 聚合
     * @throws IllegalArgumentException 当持久化数据不满足领域约束时抛出
     * @throws NullPointerException     当必需字段为 {@code null} 时抛出
     */
    Host toDomain() {
        return Host.reconstitute(
            new HostId(UUID.fromString(id)),
            displayName,
            hostname,
            port,
            username,
            new CredentialReference(UUID.fromString(credentialReference)),
            new SshHostKeyFingerprint(hostKeyFingerprint)
        );
    }
}
