package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.response;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 提供首次连接时需要用户核对的服务器身份。
 *
 * <p>数据来自后端实际探测结果，不代表已经信任服务器或登录成功。
 * 确认标识只供后续确认请求使用，不应记录到日志。</p>
 *
 * @param confirmationId 后端签发的短期、单次确认标识
 * @param hostId         本次探测对应的主机配置标识
 * @param hostname       探测时的主机名或 IP 地址
 * @param port           探测时的 SSH 端口
 * @param username       探测时配置的登录用户名
 * @param keyAlgorithm   服务器实际提供的公钥类型
 * @param fingerprint    服务器公钥的 SHA-256 指纹
 * @param expiresAt      确认标识的有效期截止时间
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record HostKeyChallengeResponse(
    UUID confirmationId,
    UUID hostId,
    String hostname,
    int port,
    String username,
    String keyAlgorithm,
    String fingerprint,
    Instant expiresAt
) {

    /**
     * 将公开应用用例返回的探测结果转换为 HTTP 响应。
     *
     * @param challenge 后端保存了对应确认记录的探测结果
     * @return 用于界面展示和后续确认的响应
     * @throws NullPointerException 当探测结果为空时抛出
     */
    public static HostKeyChallengeResponse from(SshHostKeyManagement.Challenge challenge) {
        Objects.requireNonNull(challenge, "Host key challenge must not be null");
        return new HostKeyChallengeResponse(
            challenge.confirmationId(),
            challenge.hostId().value(),
            challenge.endpoint().hostname(),
            challenge.endpoint().port(),
            challenge.endpoint().username(),
            challenge.keyAlgorithm(),
            challenge.fingerprint().value(),
            challenge.expiresAt()
        );
    }

    /**
     * 避免默认文本表示输出确认标识。
     *
     * @return 不包含确认标识的固定描述
     */
    @Override
    public String toString() {
        return "HostKeyChallengeResponse[redacted]";
    }

}
