package com.lavyoung.ai.linkssh.host.internal.domain;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.SshEndpoint;

import java.util.Objects;
import java.util.Optional;

/**
 * 表示用户保存和管理的 SSH 主机配置。
 *
 * <p>配置允许尚未关联凭据或尚未确认服务器身份。
 * 保存配置不代表服务器在线，也不代表已经具备连接条件。</p>
 *
 * <p>本聚合不保存密码、私钥正文和运行中的 SSH 会话。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class Host {

    /**
     * 主机配置的稳定身份。
     */
    private final HostId id;

    /**
     * 用户可识别的配置名称。
     */
    private HostDisplayName displayName;

    /**
     * 地址、端口和登录用户名。
     */
    private SshEndpoint endpoint;

    /**
     * 已关联的凭据引用，未配置时为 null。
     */
    private CredentialReference credentialReference;

    /**
     * 已确认的服务器身份，未确认时为 null。
     */
    private HostKeyTrust hostKeyTrust;

    private Host(HostId id, HostDisplayName displayName, SshEndpoint endpoint, CredentialReference credentialReference, HostKeyTrust hostKeyTrust) {
        this.id = Objects.requireNonNull(id, "Host id must not be null");
        this.displayName = Objects.requireNonNull(displayName, "Host display name must not be null");
        this.endpoint = Objects.requireNonNull(endpoint, "SSH endpoint must not be null");

        if (hostKeyTrust != null && !hostKeyTrust.appliesTo(endpoint)) {
            throw new IllegalArgumentException("Host key trust must belong to the current endpoint");
        }

        this.credentialReference = credentialReference;
        this.hostKeyTrust = hostKeyTrust;
    }

    /**
     * 离线创建主机配置。
     *
     * <p>不关联凭据、不授予服务器信任，也不访问网络。</p>
     *
     * @param displayName 用户可识别的名称
     * @param endpoint    已校验的地址、端口和登录用户名
     * @return 具有新身份的主机配置
     * @throws NullPointerException     当必需参数为 null 时抛出
     * @throws IllegalArgumentException 当名称为空白时抛出
     */
    public static Host create(String displayName, SshEndpoint endpoint) {
        return new Host(HostId.newId(), new HostDisplayName(displayName), endpoint, null, null);
    }

    /**
     * 从持久化状态还原主机配置。
     *
     * <p>还原不会生成新身份，也不会绕过配置与信任归属校验。</p>
     *
     * @param id                  已有主机标识
     * @param displayName         用户可识别的名称
     * @param endpoint            地址、端口和登录用户名
     * @param credentialReference 已关联凭据，未配置时为 null
     * @param hostKeyTrust        已确认信任，未确认时为 null
     * @return 还原后的主机配置
     * @throws NullPointerException     当必需参数为 null 时抛出
     * @throws IllegalArgumentException 当名称非法或信任属于其他地址时抛出
     */
    public static Host reconstitute(HostId id, String displayName, SshEndpoint endpoint, CredentialReference credentialReference, HostKeyTrust hostKeyTrust) {
        return new Host(id, new HostDisplayName(displayName), endpoint, credentialReference, hostKeyTrust);
    }

    /**
     * 原子修改普通连接配置。
     *
     * <p>地址或端口变化时清除已有信任；仅修改名称或用户名时保留。
     * 不修改凭据关联，也不接受新的可信指纹。</p>
     *
     * @param displayName 新显示名称
     * @param endpoint    新地址、端口和登录用户名
     * @throws NullPointerException     当必需参数为 null 时抛出
     * @throws IllegalArgumentException 当名称非法时抛出
     */
    public void updateConfiguration(String displayName, SshEndpoint endpoint) {
        HostDisplayName updatedName = new HostDisplayName(displayName);
        SshEndpoint updatedEndpoint = Objects.requireNonNull(endpoint, "SSH endpoint must not be null");

        HostKeyTrust retainedTrust = hostKeyTrust != null && hostKeyTrust.appliesTo(updatedEndpoint) ? hostKeyTrust : null;

        this.displayName = updatedName;
        this.endpoint = updatedEndpoint;
        this.hostKeyTrust = retainedTrust;
    }

    /**
     * 关联已经由受控凭据用例保存的凭据。
     *
     * <p>只保存引用，不读取正文；引用存在不保证凭据存储当前可用。</p>
     *
     * @param reference 已保存的凭据引用
     * @throws NullPointerException 当引用为 null 时抛出
     */
    public void associateCredential(CredentialReference reference) {
        this.credentialReference = Objects.requireNonNull(reference, "Credential reference must not be null");
    }

    /**
     * 解除凭据关联，不删除凭据存储中的正文。
     */
    public void removeCredentialAssociation() {
        this.credentialReference = null;
    }

    /**
     * 记录已经完成受控确认的服务器身份。
     *
     * <p>应用层负责验证确认操作的授权、归属、有效期和重放。
     * 本聚合再次检查信任是否属于当前服务器地址。</p>
     *
     * @param trust 已确认的完整服务器信任记录
     * @throws NullPointerException     当信任为 null 时抛出
     * @throws IllegalArgumentException 当信任属于其他地址时抛出
     */
    public void trustHostKey(HostKeyTrust trust) {
        Objects.requireNonNull(trust, "Host key trust must not be null");

        if (!trust.appliesTo(endpoint)) {
            throw new IllegalArgumentException("Host key trust must belong to the current endpoint");
        }

        this.hostKeyTrust = trust;
    }

    /**
     * 清除服务器信任，后续连接必须重新确认。
     */
    public void clearHostKeyTrust() {
        this.hostKeyTrust = null;
    }

    /**
     * 在配置条件齐备时组装完整连接目标。
     *
     * <p>仅表示配置具备连接条件，不保证服务器可达、凭据可用或认证成功。</p>
     *
     * @return 完整目标；缺少凭据关联或服务器信任时为空
     */
    public Optional<SshConnectionTarget> connectionTargetIfReady() {
        if (credentialReference == null || hostKeyTrust == null) {
            return Optional.empty();
        }

        return Optional.of(new SshConnectionTarget(id, endpoint.hostname(), endpoint.port(), endpoint.username(), credentialReference, hostKeyTrust.getFingerprint()));
    }

    /**
     * 返回主机配置的稳定身份。
     *
     * @return 主机标识
     */
    public HostId id() {
        return id;
    }

    /**
     * 返回用户可识别的名称。
     *
     * @return 主机显示名称
     */
    public HostDisplayName displayName() {
        return displayName;
    }

    /**
     * 返回普通连接配置，不要求凭据和信任齐备。
     *
     * @return 地址、端口和用户名
     */
    public SshEndpoint endpoint() {
        return endpoint;
    }

    /**
     * 返回已关联凭据。
     *
     * @return 凭据引用；未配置时为空
     */
    public Optional<CredentialReference> credentialReference() {
        return Optional.ofNullable(credentialReference);
    }

    /**
     * 返回已确认的服务器身份。
     *
     * @return 完整信任记录；尚未确认时为空
     */
    public Optional<HostKeyTrust> hostKeyTrust() {
        return Optional.ofNullable(hostKeyTrust);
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
