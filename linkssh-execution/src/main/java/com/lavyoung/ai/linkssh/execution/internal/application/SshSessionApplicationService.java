package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.SshSessionStatus;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * 编排已保存主机配置与 SSH 会话端口。
 *
 * <p>通过 Host 的公开门面读取配置，不访问其内部仓储。
 * 网络连接不包裹在数据库事务中，运行状态由会话端口管理。</p>
 *
 * <p>构造器由 Lombok 生成，接收两个必需依赖，并拒绝空依赖。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@RequiredArgsConstructor
public final class SshSessionApplicationService implements SshSessionManagement {

    /**
     * 提供已保存主机配置的公开查询能力。
     */
    @NonNull
    private final HostManagement hostManagement;

    /**
     * 提供连接、断开和状态查询的 SSH 出站能力。
     */
    @NonNull
    private final SshSessionPort sessionPort;

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<SshConnectionResult> connect(ConnectCommand command) {
        Objects.requireNonNull(command, "Connect command must not be null");

        return hostManagement.findById(command.hostId())
            .map(details -> {
                SshConnectionTarget target = new SshConnectionTarget(
                    details.hostId(),
                    details.hostname(),
                    details.port(),
                    details.username(),
                    details.credentialReference(),
                    details.expectedHostKeyFingerprint()
                );

                return sessionPort.connect(
                    command.sessionId(),
                    target,
                    command.connectTimeout(),
                    command.authenticationTimeout()
                );
            });
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void disconnect(SshSessionId sessionId, Duration closeTimeout) {
        Objects.requireNonNull(sessionId, "SSH session id must not be null");
        Objects.requireNonNull(closeTimeout, "Close timeout must not be null");

        if (closeTimeout.isZero() || closeTimeout.isNegative()) {
            throw new IllegalArgumentException("Close timeout must be positive");
        }

        sessionPort.disconnect(sessionId, closeTimeout);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<SshSessionStatus> findStatus(SshSessionId sessionId) {
        Objects.requireNonNull(sessionId, "SSH session id must not be null");
        return sessionPort.findStatus(sessionId);
    }
}
