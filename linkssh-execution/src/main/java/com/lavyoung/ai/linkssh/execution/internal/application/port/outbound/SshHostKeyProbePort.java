package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;

import java.io.Serial;
import java.time.Duration;
import java.util.Objects;

/**
 * 定义服务器主机公钥的受限探测能力。
 *
 * <p>仅获取服务器提供的公钥身份，不进行用户认证、
 * 不创建交互式会话、不执行命令，也不保存服务器信任。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshHostKeyProbePort {

    /**
     * 在指定等待时间内读取服务器主机公钥身份。
     *
     * <p>实现必须限制资源使用，并在成功、失败或中断后清理连接。
     * 不读取默认私钥、不解析已保存凭据，也不发送密码。</p>
     *
     * <p>返回的是观察结果，不代表服务器可信。
     * 应用层必须通过独立确认流程才能建立信任。</p>
     *
     * @param endpoint 待探测的服务器目标
     * @param timeout  正数等待时间，由应用层限制最大值
     * @return 绑定本次目标的未信任公钥信息
     * @throws NullPointerException     当必需参数为空时抛出
     * @throws IllegalArgumentException 当超时不为正数时抛出
     * @throws ProbeException           当探测未能完成时抛出
     * @throws InterruptedException     当等待被中断时清理资源后传播
     */
    Observation probe(SshEndpoint endpoint, Duration timeout) throws InterruptedException;

    /**
     * 表示服务器在本次探测中提供的公钥身份。
     *
     * <p>不能直接用作已经确认的信任记录。</p>
     *
     * @param endpoint     本次探测使用的配置快照
     * @param keyAlgorithm 服务器公钥的真实类型
     * @param fingerprint  服务器公钥的 SHA-256 指纹
     */
    record Observation(SshEndpoint endpoint, String keyAlgorithm, SshHostKeyFingerprint fingerprint) {

        /**
         * 创建完整的公钥观察结果。
         *
         * @throws NullPointerException 当任一字段为空时抛出
         * @throws IllegalArgumentException 当密钥类型为空白时抛出
         */
        public Observation {
            Objects.requireNonNull(endpoint, "SSH endpoint must not be null");
            Objects.requireNonNull(keyAlgorithm, "Host key algorithm must not be null");
            Objects.requireNonNull(fingerprint, "Host key fingerprint must not be null");

            keyAlgorithm = keyAlgorithm.strip();

            if (keyAlgorithm.isEmpty()) {
                throw new IllegalArgumentException("Host key algorithm must not be blank");
            }
        }
    }

    /**
     * 表达公钥探测的失败原因，不包含底层异常消息。
     */
    enum Failure {
        /**
         * 未在等待时间内取得公钥。
         */
        TIMEOUT,

        /**
         * 无法连接到目标服务器。
         */
        UNREACHABLE,

        /**
         * 当前探测并发容量已满。
         */
        CAPACITY_EXCEEDED,

        /**
         * 其他未预期的探测故障。
         */
        UNEXPECTED
    }

    /**
     * 保留内部原因的公钥探测异常。
     *
     * <p>顶层消息仅包含固定分类。cause 供内部诊断使用，
     * 协议适配器不得将原始异常链序列化给客户端。</p>
     */
    final class ProbeException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * 不含秘密或平台消息的失败分类。
         */
        private final Failure failure;

        /**
         * 创建保留诊断原因的探测异常。
         *
         * @param failure 稳定失败分类
         * @param cause   原始内部原因，无底层异常时为 null
         * @throws NullPointerException 当分类为空时抛出
         */
        public ProbeException(Failure failure, Throwable cause) {
            super("SSH host key probe failed: " + Objects.requireNonNull(failure, "Probe failure must not be null").name(),
                cause
            );
            this.failure = failure;
        }

        /**
         * 返回稳定的探测失败分类。
         *
         * @return 不包含底层异常消息的分类
         */
        public Failure failure() {
            return failure;
        }
    }
}
