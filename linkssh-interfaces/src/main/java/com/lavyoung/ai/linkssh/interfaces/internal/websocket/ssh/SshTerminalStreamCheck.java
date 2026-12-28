package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupResults.Entry;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import lombok.AccessLevel;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 执行一轮终端流结果收集及待绑定超时检查。
 *
 * <p>先消费已完成结果，再提交到期流的异步清理；本线程不等待 SSH 清理。
 * 单条观察或提交故障保留原始异常并继续处理其他条目。
 * 本组件不启动调度、不执行停机流程，也不释放流资源额度。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class SshTerminalStreamCheck {

    /**
     * 共享流登记，提供到期原始预留，关闭执行前仍由流服务复核。
     */
    @NonNull
    private final SshTerminalStreamRegistry registry;
    /**
     * 共享结果登记，负责唯一观察、最终清理诊断和单次消费。
     */
    @NonNull
    private final SshTerminalCleanupResults results;
    /**
     * 共享提交入口，统一结果占位及任务去重。
     */
    @NonNull
    private final SshTerminalCleanupSubmission submission;
    /**
     * 复用已有关闭流程，通过 Execution 公开用例回收实际终端。
     */
    @NonNull
    private final SshTerminalStreamService streams;
    /**
     * 装配方提供的正数后台清理预算，复用已有配置及流服务的时长校验。
     */
    @NonNull
    private final Duration cleanupTimeout;

    /**
     * 执行一轮检查，保留逐项故障供生命周期所有者处理。
     *
     * <p>已经完成的清理失败由结果组件诊断，本方法不再次记录。
     * 返回的检查故障仍含原始原因，调用方必须处理；交接故障中的只读句柄
     * 也必须继续保留，不能按未提交处理。中断时保留标记并停止本轮新操作。</p>
     *
     * @return 不可变的检查故障列表，无故障时为空；不包含已诊断的清理失败
     * @throws RuntimeException 全局查询或检查发生故障，保留本轮已收集的原因
     * @throws Error            严重故障，保留本轮已收集的原因后继续传播
     */
    List<Failure> check() {
        List<Failure> failures = new ArrayList<>();
        try {
            for (Entry entry : results.snapshot()) {
                if (Thread.currentThread().isInterrupted()) {
                    return List.copyOf(failures);
                }
                try {
                    results.collect(entry);
                } catch (RuntimeException failure) {
                    failures.add(new Failure(entry.reservation(), entry.reason(), Stage.COLLECT_RESULTS, failure));
                }
            }

            if (Thread.currentThread().isInterrupted()) {
                return List.copyOf(failures);
            }
            for (Reservation reservation : registry.findAttachTimeoutCandidates()) {
                if (Thread.currentThread().isInterrupted()) {
                    break;
                }
                try {
                    submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, () -> {
                        streams.close(reservation, CloseReason.ATTACH_TIMEOUT, cleanupTimeout);
                        return null;
                    });
                } catch (RuntimeException failure) {
                    failures.add(new Failure(reservation, CloseReason.ATTACH_TIMEOUT, Stage.SUBMIT_TIMEOUT_CLEANUP, failure));
                }
            }
            return List.copyOf(failures);
        } catch (RuntimeException | Error failure) {
            for (Failure observed : failures) {
                if (failure != observed.cause()) {
                    failure.addSuppressed(observed.cause());
                }
            }
            throw failure;
        }
    }

    /**
     * 检查故障发生的内部阶段，不作为客户端错误码。
     */
    enum Stage {
        COLLECT_RESULTS, SUBMIT_TIMEOUT_CLEANUP
    }

    /**
     * 保留检查故障的上下文及原始原因，仅供内部生命周期所有者处理。
     *
     * @param reservation 对应操作的原始流预留
     * @param reason      本次清理的服务端原因
     * @param stage       观察或提交阶段
     * @param cause       未被丢弃的原始故障，可包含已接收任务的只读句柄
     */
    record Failure(Reservation reservation, CloseReason reason, Stage stage, RuntimeException cause) {

        Failure {
            Objects.requireNonNull(reservation, "Stream reservation must not be null");
            Objects.requireNonNull(reason, "Cleanup reason must not be null");
            Objects.requireNonNull(stage, "Check stage must not be null");
            Objects.requireNonNull(cause, "Check failure must not be null");
        }

        @Override
        public String toString() {
            return "TerminalStreamCheckFailure[redacted]";
        }
    }
}
