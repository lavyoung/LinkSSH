package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Objects;

/**
 * 集中维护 HTTP 入口发起 SSH 操作时的等待预算。
 *
 * <p>默认值在本类型定义，允许部署配置按操作覆盖。
 * 所有预算在启动时校验，不接受客户端通过请求正文指定。</p>
 *
 * @param probe          未认证公钥探测的总等待预算，不超过公开用例上限
 * @param connect        建立 SSH 网络连接的等待预算
 * @param authentication SSH 身份认证的等待预算
 * @param close          显式断开父 SSH 会话的等待预算
 * @param terminalOpen   在已有 SSH 连接上打开终端的等待预算
 * @param terminalClose  显式关闭终端的等待预算，不代替后台资源清理预算
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 * @since 0.1.0
 */
@ConfigurationProperties("linkssh.ssh.timeouts")
public record SshTimeoutProperties(
    @DefaultValue("10s") Duration probe,
    @DefaultValue("10s") Duration connect,
    @DefaultValue("10s") Duration authentication,
    @DefaultValue("5s") Duration close,
    @DefaultValue("10s") Duration terminalOpen,
    @DefaultValue("5s") Duration terminalClose) {
    /**
     * 创建不可变预算，拒绝无效部署配置。
     *
     * @throws IllegalArgumentException 预算非正、无法表示为纳秒或探测超过公开上限时抛出
     * @throws NullPointerException     任一预算缺失时抛出
     */
    public SshTimeoutProperties {
        for (Duration value : new Duration[]{probe, connect, authentication, close, terminalOpen, terminalClose}) {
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
