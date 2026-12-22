package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.SshSessionStatus;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;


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
public final class SshSessionApplicationService implements SshSessionManagement {

    /**
     * 提供已保存主机配置的公开查询能力。
     */
    private final HostManagement hostManagement;

    /**
     * 提供连接、断开和状态查询的 SSH 出站能力。
     */
    private final SshSessionPort sessionPort;

    /**
     * 当前应用服务独占的连接归属索引。
     */
    private final SshSessionOwnership owners;

    /**
     * 连接失败及发现自然断连时的底层资源关闭预算。
     */
    private final Duration cleanupTimeout;


    /**
     * 创建连接用例及其有界归属表。
     *
     * @param hosts          主机配置公开门面
     * @param sessions       SSH 资源端口
     * @param capacity       正在连接和已连接的总容量，范围 1 至 1024
     * @param cleanupTimeout 失败补偿及自然断连的清理等待时间
     * @throws NullPointerException     当依赖或超时为空时抛出
     * @throws IllegalArgumentException 当容量或超时非法时抛出
     */
    public SshSessionApplicationService(HostManagement hosts, SshSessionPort sessions,
                                        int capacity, Duration cleanupTimeout) {
        this.hostManagement = Objects.requireNonNull(hosts, "Host management must not be null");
        this.sessionPort = Objects.requireNonNull(sessions, "SSH session port must not be null");
        this.owners = new SshSessionOwnership(capacity);
        requirePositive(cleanupTimeout);
        this.cleanupTimeout = cleanupTimeout;
    }


    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<SshConnectionResult> connect(ConnectCommand command) {
        Objects.requireNonNull(command, "Connect command must not be null");

        Optional<HostManagement.ConnectionPreparation> prepareConnection = hostManagement.prepareConnection(command.hostId());
        if (prepareConnection.isEmpty()) {
            return Optional.empty();
        }

        if (prepareConnection.orElseThrow() instanceof HostManagement.Pending(
            boolean credentialRequired, boolean hostKeyTrustRequired
        )) {
            return Optional.of(new SshConnectionResult.ConfigurationRequired(
                command.sessionId(),
                credentialRequired,
                hostKeyTrustRequired
            ));
        }

        SshConnectionTarget target = ((HostManagement.Ready) prepareConnection.orElseThrow()).target();
        Optional<SshSessionOwnership.Ownership> reserved = owners.reserve(command.callerSessionId(), command.sessionId());
        if (reserved.isEmpty()) {
            return Optional.of(new SshConnectionResult.Busy(command.sessionId()));
        }

        SshSessionOwnership.Ownership ownership = reserved.orElseThrow();

        // 同一连接串行处理，不占用全局归属表锁等待网络。
        synchronized (ownership) {
            //登记后，断开操作可能先取得锁并完成清理。
            if (!isCurrent(ownership)) {
                return Optional.of(new SshConnectionResult.Busy(command.sessionId()));
            }

            SshConnectionResult result;
            try {
                result = Objects.requireNonNull(sessionPort.connect(command.sessionId(), target, command.connectTimeout(),
                    command.authenticationTimeout()));

                if (!command.sessionId().equals(result.sessionId()) || !(result instanceof SshConnectionResult.Connected
                    || result instanceof SshConnectionResult.Failed)) {
                    throw new IllegalStateException("Unexpected SSH adapter result");
                }
            } catch (RuntimeException | Error e) {
                try {
                    cleanup(ownership, cleanupTimeout);
                } catch (RuntimeException | Error t) {
                    if (t != e) {
                        e.addSuppressed(t);
                    }
                }
                throw e;
            }

            if (result instanceof SshConnectionResult.Failed) {
                cleanup(ownership, cleanupTimeout);
            }

            return Optional.of(result);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void disconnect(UUID callerSessionId, SshSessionId sessionId, Duration closeTimeout) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(sessionId, "SSH session id must not be null");
        requirePositive(closeTimeout);

        Optional<SshSessionOwnership.Ownership> found = owners.find(callerSessionId, sessionId);
        if (found.isEmpty()) {
            return;
        }

        SshSessionOwnership.Ownership ownership = found.orElseThrow();
        synchronized (ownership) {
            if (isCurrent(ownership)) {
                cleanup(ownership, closeTimeout);
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<SshSessionStatus> findStatus(UUID callerSessionId, SshSessionId sessionId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(sessionId, "SSH session id must not be null");

        Optional<SshSessionOwnership.Ownership> found = owners.find(callerSessionId, sessionId);
        if (found.isEmpty()) {
            return Optional.empty();
        }

        SshSessionOwnership.Ownership ownership = found.orElseThrow();
        synchronized (ownership) {
            if (!isCurrent(ownership)) {
                return Optional.empty();
            }

            Optional<SshSessionStatus> status = sessionPort.findStatus(ownership.sessionId());
            if (status.isEmpty() || status.orElseThrow() == SshSessionStatus.DISCONNECTED
                || status.orElseThrow() == SshSessionStatus.FAILED) {
                cleanup(ownership, cleanupTimeout);
                return Optional.empty();
            }
            return status;
        }
    }

    /**
     * 确认等待单连接锁期间，原归属没有被移除或替换。
     */
    private boolean isCurrent(SshSessionOwnership.Ownership ownership) {
        return owners.find(ownership.callerSessionId(), ownership.sessionId())
            .filter(current -> current == ownership)
            .isPresent();
    }

    /**
     * 资源清理成功后才释放归属，失败时保留记录供再次清理。
     */
    private void cleanup(SshSessionOwnership.Ownership ownership, Duration timeout) {
        sessionPort.disconnect(ownership.sessionId(), timeout);
        owners.release(ownership);
    }

    /**
     * 校验底层关闭等待预算。
     */
    private static void requirePositive(Duration timeout) {
        Objects.requireNonNull(timeout, "SSH cleanup timeout must not be null");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("SSH cleanup timeout must be positive");
        }
    }
}
