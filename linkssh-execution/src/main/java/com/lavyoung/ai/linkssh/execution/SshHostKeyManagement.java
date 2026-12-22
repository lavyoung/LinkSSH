package com.lavyoung.ai.linkssh.execution;

import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;

import java.io.Serial;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 提供首次连接前的服务器身份探测和受控信任确认。
 *
 * <p>探测不进行用户认证，也不自动建立信任。
 * 确认使用后端保存的观察结果，不接受客户端提供的可信指纹。</p>
 *
 * <p>调用者会话必须由可信入口验证，调用方仍须检查主机访问权限。
 * 本门面不替代身份认证或授权。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshHostKeyManagement {

    /**
     * 单次公钥探测允许的最长等待预算，适配器及配置必须遵守。
     */
    Duration MAX_PROBE_TIMEOUT = Duration.ofSeconds(30);

    /**
     * 探测尚未受信任的主机，并签发短期确认标识。
     *
     * @param command 调用者会话、主机及最大等待时间
     * @return 待确认信息，或者明确的业务拒绝
     * @throws NullPointerException 当命令为空时抛出
     * @throws ProbeException       当网络或协议探测失败时抛出
     * @throws InterruptedException 当探测等待被中断时传播
     * @throws RuntimeException     当主机配置读取失败时继续传播
     */
    ProbeResult probe(ProbeCommand command) throws InterruptedException;

    /**
     * 消费短期确认记录，并保存首次服务器信任。
     *
     * <p>确认记录必须归属于当前调用者和主机，且未过期、未被消费。
     * 保存前再次核对配置快照，不覆盖另一份已有信任。</p>
     *
     * @param command 调用者会话、主机及确认标识
     * @return 确认结果
     * @throws NullPointerException 当命令为空时抛出
     * @throws RuntimeException     当持久化失败时继续传播，不恢复确认标识
     */
    ConfirmationResult confirm(ConfirmCommand command);

    /**
     * 描述一次有界的主机身份探测。
     *
     * @param callerSessionId 可信入口验证的调用者会话标识
     * @param hostId          需要探测的已保存主机
     * @param timeout         最大等待时间，最长三十秒
     */
    record ProbeCommand(UUID callerSessionId, HostId hostId, Duration timeout) {

        /**
         * 创建参数完整的探测命令。
         *
         * @throws NullPointerException     当任一参数为空时抛出
         * @throws IllegalArgumentException 当等待时间不在允许范围时抛出
         */
        public ProbeCommand {
            Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
            Objects.requireNonNull(hostId, "Host id must not be null");
            timeout = DurationChecks.requirePositive(timeout, "Probe timeout");

            if (timeout.compareTo(MAX_PROBE_TIMEOUT) > 0) {
                throw new IllegalArgumentException("Probe timeout must not exceed 30 seconds");
            }
        }
    }

    /**
     * 描述一次明确的用户信任确认。
     *
     * @param callerSessionId 可信入口验证的当前调用者会话标识
     * @param hostId          用户正在确认的主机
     * @param confirmationId  后端探测成功后签发的确认标识
     */
    record ConfirmCommand(UUID callerSessionId, HostId hostId, UUID confirmationId) {

        /**
         * 创建参数完整的确认命令。
         *
         * @throws NullPointerException 当任一参数为空时抛出
         */
        public ConfirmCommand {
            Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
            Objects.requireNonNull(hostId, "Host id must not be null");
            Objects.requireNonNull(confirmationId, "Confirmation id must not be null");
        }

        /**
         * 避免默认对象输出泄露确认标识。
         *
         * @return 不包含确认标识的固定描述
         */
        @Override
        public String toString() {
            return "HostKeyConfirmCommand[redacted]";
        }
    }

    /**
     * 表达探测完成后的待确认信息或业务拒绝。
     */
    sealed interface ProbeResult permits Challenge, ProbeRejection {
    }

    /**
     * 提供给界面展示的未信任服务器身份。
     *
     * <p>用户应核对目标与指纹后明确确认。
     * 本结果不表示已经保存信任或成功登录。</p>
     *
     * @param confirmationId 后端签发的单次确认标识
     * @param hostId         本次探测对应的主机
     * @param endpoint       探测时的地址、端口和用户名快照
     * @param keyAlgorithm   服务器提供的真实公钥类型
     * @param fingerprint    服务器公钥的 SHA-256 指纹
     * @param expiresAt      确认标识的有效期截止时间
     */
    record Challenge(
        UUID confirmationId,
        HostId hostId,
        SshEndpoint endpoint,
        String keyAlgorithm,
        SshHostKeyFingerprint fingerprint,
        Instant expiresAt) implements ProbeResult {

        /**
         * 创建完整的待确认信息。
         *
         * @throws NullPointerException     当任一参数为空时抛出
         * @throws IllegalArgumentException 当密钥类型为空白时抛出
         */
        public Challenge {
            Objects.requireNonNull(confirmationId, "Confirmation id must not be null");
            Objects.requireNonNull(hostId, "Host id must not be null");
            Objects.requireNonNull(endpoint, "SSH endpoint must not be null");
            Objects.requireNonNull(keyAlgorithm, "Host key algorithm must not be null");
            Objects.requireNonNull(fingerprint, "Host key fingerprint must not be null");
            Objects.requireNonNull(expiresAt, "Expiry time must not be null");

            keyAlgorithm = keyAlgorithm.strip();
            if (keyAlgorithm.isEmpty()) {
                throw new IllegalArgumentException("Host key algorithm must not be blank");
            }
        }

        /**
         * 避免默认对象输出泄露确认标识。
         *
         * @return 不包含确认标识的固定描述
         */
        @Override
        public String toString() {
            return "HostKeyChallenge[redacted]";
        }
    }

    /**
     * 表达无法签发确认信息的业务原因。
     */
    enum ProbeRejection implements ProbeResult {
        /**
         * 主机不存在。
         */
        HOST_NOT_FOUND,
        /**
         * 配置在探测期间发生变化，需要重新探测。
         */
        ENDPOINT_CHANGED,
        /**
         * 已有服务器信任，首次确认流程不用于替换它。
         */
        HOST_ALREADY_TRUSTED,
        /**
         * 探测或待确认记录容量已满。
         */
        CAPACITY_EXCEEDED
    }

    /**
     * 表达用户确认后的业务结果。
     */
    enum ConfirmationResult {
        /**
         * 已保存，或者相同服务器身份已经受信任。
         */
        CONFIRMED,
        /**
         * 确认记录不存在、过期、已消费或者归属不符。
         */
        INVALID_CONFIRMATION,
        /**
         * 主机已不存在。
         */
        HOST_NOT_FOUND,
        /**
         * 当前配置与探测时不同，需要重新探测确认。
         */
        ENDPOINT_CHANGED,
        /**
         * 已经保存另一份服务器信任，不允许直接覆盖。
         */
        HOST_KEY_CONFLICT
    }

    /**
     * 表达探测的技术故障分类，不包含底层异常消息。
     */
    enum ProbeFailure {
        /**
         * 未在等待时间内取得公钥。
         */
        TIMEOUT,
        /**
         * 无法连接目标服务器。
         */
        UNREACHABLE,
        /**
         * 其他未预期的协议或资源故障。
         */
        UNEXPECTED
    }

    /**
     * 保留内部诊断原因的公开探测异常。
     *
     * <p>协议适配器只映射稳定分类，不序列化原始异常链，
     * 也不得直接将异常消息或堆栈返回客户端。</p>
     */
    final class ProbeException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * 可供协议边界映射的稳定分类。
         */
        private final ProbeFailure failure;

        /**
         * 创建保留原因的探测异常。
         *
         * @param failure 稳定故障分类
         * @param cause   原始内部原因，无底层原因时为 null
         * @throws NullPointerException 当分类为空时抛出
         */
        public ProbeException(ProbeFailure failure, Throwable cause) {
            super("SSH host key probe failed: " + Objects.requireNonNull(failure, "Probe failure must not be null").name(),
                cause);
            this.failure = failure;
        }

        /**
         * 返回稳定的探测故障分类。
         *
         * @return 不包含内部异常消息的分类
         */
        public ProbeFailure failure() {
            return failure;
        }
    }
}
