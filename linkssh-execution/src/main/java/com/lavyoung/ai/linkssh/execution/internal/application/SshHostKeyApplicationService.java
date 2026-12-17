package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshHostKeyProbePort;
import com.lavyoung.ai.linkssh.host.HostManagement;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Objects;
import java.util.Optional;

/**
 * 编排服务器公钥探测与首次信任确认。
 *
 * <p>通过 Host 公开门面读取配置和保存信任，通过探测端口获取公钥。
 * 网络等待不包裹在数据库事务中。</p>
 *
 * <p>短期确认记录由当前服务实例持有，应用重启后失效。
 * 运行时应将本服务装配为单例，以保持容量限制和确认记录一致。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Slf4j
@RequiredArgsConstructor
public class SshHostKeyApplicationService implements SshHostKeyManagement {

    /**
     * 提供主机配置查询和受控信任保存能力。
     */
    @NonNull
    private final HostManagement hostManagement;

    /**
     * 只观察服务器公钥、不进行用户认证的出站端口。
     */
    @NonNull
    private final SshHostKeyProbePort probePort;

    /**
     * 保存当前进程中等待用户确认的短期观察记录。
     */
    private final HostKeyConfirmationRegistry confirmations = new HostKeyConfirmationRegistry();


    @Override
    public ProbeResult probe(ProbeCommand command) throws InterruptedException {
        Objects.requireNonNull(command, "Probe command must not be null");
        checkInterruption();

        Optional<HostManagement.Details> existing = hostManagement.findById(command.hostId());
        if (existing.isEmpty()) {
            return ProbeRejection.HOST_NOT_FOUND;
        }

        HostManagement.Details snapshot = existing.orElseThrow();
        if (snapshot.hostKeyTrusted()) {
            return ProbeRejection.HOST_ALREADY_TRUSTED;
        }

        SshHostKeyProbePort.Observation observation;
        try {
            observation = Objects.requireNonNull(probePort.probe(snapshot.endpoint(), command.timeout()),
                "SSH host key observation must not be null");
        } catch (SshHostKeyProbePort.ProbeException e) {
            if (e.failure() == SshHostKeyProbePort.Failure.CAPACITY_EXCEEDED && e.getCause() == null && e.getSuppressed().length == 0) {
                return ProbeRejection.CAPACITY_EXCEEDED;
            }
            throw toPublicFailure(e);
        }

        checkInterruption();
        if (!snapshot.endpoint().equals(observation.endpoint())) {
            throw new ProbeException(ProbeFailure.UNEXPECTED, new IllegalStateException("SSH probe returned an observation for a different endpoint"));
        }

        Optional<HostManagement.Details> current = hostManagement.findById(command.hostId());
        if (current.isEmpty()) {
            return ProbeRejection.HOST_NOT_FOUND;
        }

        HostManagement.Details latest = current.orElseThrow();
        if (!snapshot.endpoint().equals(latest.endpoint())) {
            return ProbeRejection.ENDPOINT_CHANGED;
        }
        if (latest.hostKeyTrusted()) {
            return ProbeRejection.HOST_ALREADY_TRUSTED;
        }

        checkInterruption();
        Optional<HostKeyConfirmationRegistry.Challenge> issued = confirmations.issue(command.callerSessionId(), command.hostId(), observation);
        if (issued.isEmpty()) {
            return ProbeRejection.CAPACITY_EXCEEDED;
        }
        HostKeyConfirmationRegistry.Challenge challenge = issued.orElseThrow();
        log.debug("SSH host key challenge issued; hostId={}", command.hostId().value());

        return new Challenge(challenge.confirmationId(), command.hostId(), observation.endpoint(),
            observation.keyAlgorithm(), observation.fingerprint(), challenge.expiresAt());
    }

    @Override
    public ConfirmationResult confirm(ConfirmCommand command) {
        Objects.requireNonNull(command, "Confirm command must not be null");
        Optional<HostKeyConfirmationRegistry.Pending> pending = confirmations.consume(command.confirmationId(), command.callerSessionId(), command.hostId());
        if (pending.isEmpty()) {
            log.debug("SSH host key confirmation rejected; hostId={}, result={}", command.hostId().value(), ConfirmationResult.INVALID_CONFIRMATION);
            return ConfirmationResult.INVALID_CONFIRMATION;
        }
        HostKeyConfirmationRegistry.Pending confirmation = pending.orElseThrow();
        SshHostKeyProbePort.Observation observation = confirmation.observation();
        HostManagement.HostKeyConfirmationResult saved = Objects.requireNonNull(hostManagement.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
            confirmation.hostId(),
            observation.endpoint(),
            observation.keyAlgorithm(),
            observation.fingerprint()
        )), "Host key confirmation result must not be null");
        ConfirmationResult result = switch (saved) {
            case CONFIRMED -> ConfirmationResult.CONFIRMED;
            case HOST_NOT_FOUND -> ConfirmationResult.HOST_NOT_FOUND;
            case ENDPOINT_CHANGED -> ConfirmationResult.ENDPOINT_CHANGED;
            case HOST_KEY_CONFLICT -> ConfirmationResult.HOST_KEY_CONFLICT;
        };

        log.info("SSH host key confirmation completed; hostId={}, result={}", command.hostId().value(), result);
        return result;
    }

    /**
     * 将内部探测故障转换为公开契约，同时保留完整诊断原因。
     *
     * @param failure 内部探测异常
     * @return 保留原异常及其 cause、suppressed 的公开异常
     */
    private static ProbeException toPublicFailure(
        SshHostKeyProbePort.ProbeException failure) {
        ProbeFailure classification = switch (failure.failure()) {
            case TIMEOUT -> ProbeFailure.TIMEOUT;
            case UNREACHABLE -> ProbeFailure.UNREACHABLE;
            case CAPACITY_EXCEEDED, UNEXPECTED -> ProbeFailure.UNEXPECTED;
        };
        return new ProbeException(classification, failure);
    }

    /**
     * 在后续读取或签发确认标识前检查调用线程是否已经取消等待。
     *
     * <p>读取中断状态不会清除标记，由上层边界继续处理取消。</p>
     *
     * @throws InterruptedException 当线程已有中断标记时抛出
     */
    private static void checkInterruption() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("SSH host key probe was interrupted");
        }
    }
}
