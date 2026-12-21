package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Objects;

/**
 * API 发起 SSH 操作时的等待策略；默认值只在此定义，启动时校验。
 *
 * @param probe          未认证公钥探测的总等待预算，不超过公开用例上限
 * @param connect        建立 SSH 网络连接的等待预算
 * @param authentication SSH 身份认证的等待预算
 * @param close          关闭 SSH 会话及释放资源的等待预算
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@ConfigurationProperties("linkssh.ssh.timeouts")
public record SshTimeoutProperties(
    @DefaultValue("10s") Duration probe,
    @DefaultValue("10s") Duration connect,
    @DefaultValue("10s") Duration authentication,
    @DefaultValue("5s") Duration close) {
    /**
     * 创建不可变预算，拒绝无效部署配置。
     *
     * @throws IllegalArgumentException 预算非正、无法表示为纳秒或探测超过公开上限时抛出
     * @throws NullPointerException     任一预算缺失时抛出
     */
    public SshTimeoutProperties {
        for (Duration value : new Duration[]{probe, connect, authentication, close}) {
            Objects.requireNonNull(value, "SSH timeout must not be null");
            if (value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException("SSH timeout must be positive");
            }
            try {
                value.toNanos();
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("SSH timeout is too large", overflow);
            }
        }
        if (probe.compareTo(SshHostKeyManagement.MAX_PROBE_TIMEOUT) > 0) {
            throw new IllegalArgumentException("Probe timeout exceeds the public execution limit");
        }
    }
}
