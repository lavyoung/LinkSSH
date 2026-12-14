package com.lavyoung.ai.linkssh.host.internal.domain;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;

import java.util.Objects;

/**
 * 表示由用户保存并管理的一台 SSH 主机。
 *
 * <p>主机以 {@link HostId} 保持稳定身份，主机地址、端口、用户名、凭据引用和
 * 期望的主机公钥指纹可以在主机生命周期中修改。修改连接信息不会改变主机身份。</p>
 *
 * <p>该聚合只保存凭据引用，不保存密码、私钥或私钥口令正文；运行中的 SSH
 * 会话和连接状态属于 Execution 上下文，也不属于该聚合。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class Host {

    private final HostId id;
    private HostDisplayName displayName;
    private SshConnectionTarget connectionTarget;

    private Host(
        HostId id,
        HostDisplayName displayName,
        SshConnectionTarget connectionTarget
    ) {
        this.id = Objects.requireNonNull(id, "Host id must not be null");
        this.displayName = Objects.requireNonNull(
            displayName,
            "Host display name must not be null"
        );
        this.connectionTarget = Objects.requireNonNull(
            connectionTarget,
            "SSH connection target must not be null"
        );

        if (!id.equals(connectionTarget.hostId())) {
            throw new IllegalArgumentException(
                "SSH connection target must belong to the same host"
            );
        }
    }

    /**
     * 创建一台新的主机。
     *
     * @param displayName                用户可识别的主机名称
     * @param hostname                   主机名、IPv4 地址或 IPv6 地址
     * @param port                       SSH 服务端口
     * @param username                   SSH 登录用户名
     * @param credentialReference        受控凭据存储中的凭据引用
     * @param expectedHostKeyFingerprint 连接时必须匹配的主机公钥指纹
     * @return 新创建的主机
     * @throws NullPointerException     当必需参数为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称为空或连接参数不合法时抛出
     */
    public static Host create(
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
        return reconstitute(
            HostId.newId(),
            displayName,
            hostname,
            port,
            username,
            credentialReference,
            expectedHostKeyFingerprint
        );
    }

    /**
     * 根据持久化数据重新组成已有主机。
     *
     * <p>该方法供 Repository Adapter 将数据库记录还原为领域对象使用。
     * 它不会生成新的主机标识，也不会绕过领域校验。</p>
     *
     * @param id                         已有主机标识
     * @param displayName                用户可识别的主机名称
     * @param hostname                   主机名、IPv4 地址或 IPv6 地址
     * @param port                       SSH 服务端口
     * @param username                   SSH 登录用户名
     * @param credentialReference        受控凭据存储中的凭据引用
     * @param expectedHostKeyFingerprint 连接时必须匹配的主机公钥指纹
     * @return 重新组成的主机
     * @throws NullPointerException     当必需参数为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称为空或连接参数不合法时抛出
     */
    public static Host reconstitute(
        HostId id,
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
        HostDisplayName normalizedDisplayName =
            new HostDisplayName(displayName);
        SshConnectionTarget connectionTarget = new SshConnectionTarget(
            id,
            hostname,
            port,
            username,
            credentialReference,
            expectedHostKeyFingerprint
        );

        return new Host(id, normalizedDisplayName, connectionTarget);
    }

    /**
     * 修改用户可识别的主机名称。
     *
     * @param displayName 新的主机名称
     * @throws NullPointerException     当名称为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称为空时抛出
     */
    public void rename(String displayName) {
        this.displayName = new HostDisplayName(displayName);
    }

    /**
     * 修改当前主机的 SSH 连接配置。
     *
     * <p>修改后仍然使用当前主机的 {@link HostId}，不会把该配置错误地关联到
     * 另一台主机。</p>
     *
     * @param hostname                   新的主机名、IPv4 地址或 IPv6 地址
     * @param port                       新的 SSH 服务端口
     * @param username                   新的 SSH 登录用户名
     * @param credentialReference        新的凭据引用
     * @param expectedHostKeyFingerprint 新的预期主机公钥指纹
     * @throws NullPointerException     当必需参数为 {@code null} 时抛出
     * @throws IllegalArgumentException 当连接参数不合法时抛出
     */
    public void changeConnection(
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
        this.connectionTarget = new SshConnectionTarget(
            id,
            hostname,
            port,
            username,
            credentialReference,
            expectedHostKeyFingerprint
        );
    }

    /**
     * 原子修改主机名称和 SSH 连接配置。
     *
     * <p>该方法会先创建并校验新的显示名称和连接目标。只有两部分都合法时，
     * 才会替换聚合中的现有状态。如果任一参数不合法，聚合保持原状态不变。</p>
     *
     * @param displayName                新的主机显示名称
     * @param hostname                   新的主机名、IPv4 地址或 IPv6 地址
     * @param port                       新的 SSH 服务端口
     * @param username                   新的 SSH 登录用户名
     * @param credentialReference        新的凭据引用
     * @param expectedHostKeyFingerprint 新的预期主机公钥指纹
     * @throws NullPointerException     当必需参数为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称为空或连接参数不合法时抛出
     */
    public void updateConfiguration(
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
        HostDisplayName updatedDisplayName =
            new HostDisplayName(displayName);
        SshConnectionTarget updatedConnectionTarget =
            new SshConnectionTarget(
                id,
                hostname,
                port,
                username,
                credentialReference,
                expectedHostKeyFingerprint
            );

        this.displayName = updatedDisplayName;
        this.connectionTarget = updatedConnectionTarget;
    }

    /**
     * 返回主机的稳定标识。
     *
     * @return 主机标识
     */
    public HostId id() {
        return id;
    }

    /**
     * 返回用户可识别的主机名称。
     *
     * @return 主机显示名称
     */
    public HostDisplayName displayName() {
        return displayName;
    }

    /**
     * 返回当前有效的 SSH 连接目标。
     *
     * @return 不包含凭据正文的 SSH 连接目标
     */
    public SshConnectionTarget connectionTarget() {
        return connectionTarget;
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) {
            return true;
        }

        return object instanceof Host host && id.equals(host.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }
}
