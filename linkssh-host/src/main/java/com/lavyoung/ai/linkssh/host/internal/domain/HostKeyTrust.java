package com.lavyoung.ai.linkssh.host.internal.domain;

import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import lombok.Getter;

import java.util.Objects;

/**
 * 表示用户已经确认的服务器主机密钥。
 *
 * <p>信任绑定服务器地址、端口、真实公钥类型和指纹。
 * 登录用户名不属于服务器身份，改变用户名不会使信任自动失效。</p>
 *
 * <p>该对象不访问网络、不替用户确认，也不表示服务器当前在线。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Getter
public final class HostKeyTrust {

    /**
     * 用户确认时的服务器地址。
     */
    private final String hostname;

    /**
     * 用户确认时的 SSH 服务端口。
     */
    private final int port;

    /**
     * 服务器提供的真实公钥类型，例如 ssh-ed25519。
     */
    private final String keyAlgorithm;

    /**
     * 用户确认的服务器公钥 SHA-256 指纹。
     */
    private final SshHostKeyFingerprint fingerprint;

    private HostKeyTrust(SshEndpoint endpoint, String keyAlgorithm, SshHostKeyFingerprint fingerprint) {
        Objects.requireNonNull(endpoint, "SSH endpoint must not be null");
        Objects.requireNonNull(keyAlgorithm, "Host key algorithm must not be null");
        Objects.requireNonNull(fingerprint, "Host key fingerprint must not be null");

        String normalizedAlgorithm = keyAlgorithm.strip();

        if (normalizedAlgorithm.isEmpty()) {
            throw new IllegalArgumentException("Host key algorithm must not be blank");
        }

        this.hostname = endpoint.hostname();
        this.port = endpoint.port();
        this.keyAlgorithm = normalizedAlgorithm;
        this.fingerprint = fingerprint;
    }

    /**
     * 记录已经完成确认的服务器主机密钥。
     *
     * <p>调用方负责先验证确认操作的授权、目标归属和有效期。
     * 本工厂只保证领域数据完整，不处理前端确认标识。</p>
     *
     * @param endpoint     确认时使用的服务器目标
     * @param keyAlgorithm 服务器提供的真实公钥类型
     * @param fingerprint  已确认的服务器公钥指纹
     * @return 完整、不可变的服务器信任记录
     * @throws NullPointerException     当任一参数为 null 时抛出
     * @throws IllegalArgumentException 当密钥类型为空白时抛出
     */
    public static HostKeyTrust confirmedFor(SshEndpoint endpoint, String keyAlgorithm, SshHostKeyFingerprint fingerprint) {
        return new HostKeyTrust(endpoint, keyAlgorithm, fingerprint);
    }

    /**
     * 判断这份信任是否适用于指定服务器地址。
     *
     * <p>只比较规范化后的地址和端口，不比较登录用户名，不解析 DNS。
     * 本判断不能代替连接时对实际服务器公钥的校验。</p>
     *
     * @param endpoint 待检查的连接目标
     * @return 地址和端口都相同时返回 true
     * @throws NullPointerException 当目标为 null 时抛出
     */
    public boolean appliesTo(SshEndpoint endpoint) {
        Objects.requireNonNull(endpoint, "SSH endpoint must not be null");

        return hostname.equals(endpoint.hostname()) && port == endpoint.port();
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) {
            return true;
        }

        return object instanceof HostKeyTrust other
            && port == other.port
            && hostname.equals(other.hostname)
            && keyAlgorithm.equals(other.keyAlgorithm)
            && fingerprint.equals(other.fingerprint);
    }

    @Override
    public int hashCode() {
        return Objects.hash(hostname, port, keyAlgorithm, fingerprint);
    }
}
