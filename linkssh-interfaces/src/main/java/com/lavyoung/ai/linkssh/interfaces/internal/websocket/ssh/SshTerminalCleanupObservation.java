package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Completion;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import lombok.AccessLevel;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 为一次已接收的清理任务提供单次诊断和可重复读取的安全结果。
 *
 * <p>每个 Accepted 由结果所有者创建并保留一个本对象，不能每次扫描时重新创建。
 * 尚未取得结果时返回空，不等待任务完成，也不取消清理。
 * 本类型不登记全局任务、不释放流额度，不启动周期检查。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class SshTerminalCleanupObservation {

    /**
     * 本次清理对应的原始流预留。
     */
    @NonNull
    private final Reservation reservation;
    /**
     * 本次清理由服务端确定的关闭原因。
     */
    @NonNull
    private final CloseReason reason;
    /**
     * 提交组件返回的只读结果句柄。
     */
    @NonNull
    private final Completion completion;
    /**
     * 最终失败诊断入口，不直接向外传播原始异常消息。
     */
    @NonNull
    private final SshTerminalCleanupDiagnostics diagnostics;

    /**
     * 同一时刻只有一个观察者可以处理并发布最终结果。
     */
    private final AtomicBoolean observing = new AtomicBoolean();

    /**
     * 已经发布的安全结果，通过 volatile 向其他观察者可见。
     */
    private volatile @Nullable Outcome outcome;

    /**
     * 尝试读取本次清理的安全结果，不等待尚未完成的任务。
     *
     * <p>其他观察者正在处理结果时返回空。观察线程中断时恢复标记，
     * 本次未取得结果时允许后续再观察。成功及已诊断失败都缓存并重复返回。</p>
     *
     * @return 已观察结果；任务未完成或本次尚未取得结果时为空
     * @throws CancellationException 底层 Future 意外取消，不能据此确认清理主体已退出
     * @throws RuntimeException      结果观察或诊断发生技术故障，保留原因供所有者处理
     */
    Optional<Outcome> poll() {
        Outcome observed = outcome;
        if (observed != null) {
            return Optional.of(observed);
        }
        if (!completion.isDone() || !observing.compareAndSet(false, true)) {
            return Optional.empty();
        }

        try {
            // 取得处理权之前，其他观察者可能已经发布了最终结果。
            observed = outcome;
            if (observed != null) {
                return Optional.of(observed);
            }

            try {
                completion.await(0);
                observed = Succeeded.INSTANCE;
            } catch (ExecutionException failure) {
                Throwable raw = failure.getCause();
                if (raw == null) {
                    raw = failure;
                }
                UUID errorId = diagnostics.recordAndGenerateErrorId(raw, reservation, reason);
                observed = new Failed(errorId);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            } catch (TimeoutException notReady) {
                return Optional.empty();
            }

            outcome = observed;
            return Optional.of(observed);
        } finally {
            observing.set(false);
        }
    }

    /**
     * 已观察完成的互斥安全结果，不包含原始异常。
     */
    sealed interface Outcome permits Succeeded, Failed {
    }

    /**
     * 清理任务正常完成；流资源是否释放由清理用例负责。
     */
    enum Succeeded implements Outcome {
        INSTANCE
    }

    /**
     * 清理任务已失败，原始原因已经经过最终诊断边界。
     *
     * @param errorId 记录该失败时实际生成的关联标识
     */
    record Failed(UUID errorId) implements Outcome {

        Failed {
            Objects.requireNonNull(errorId, "Cleanup errorId must not be null");
        }
    }
}
