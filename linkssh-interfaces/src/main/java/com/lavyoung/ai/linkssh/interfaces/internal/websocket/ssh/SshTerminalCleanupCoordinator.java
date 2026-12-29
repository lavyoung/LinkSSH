package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.springframework.core.task.AsyncTaskExecutor;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 独占清理任务的有界登记、执行结果和单次诊断。
 *
 * <p>完整任务先登记再执行，结果观察后才移除。私有 FutureTask 不向外暴露，
 * 工作线程退出与结果消费分别确认；本组件不释放流或 Execution 资源额度。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalCleanupCoordinator {

    /**
     * 所有尚未消费的任务记录共用的容量。
     */
    private final int capacity;
    /**
     * 单次后台清理预算，以纳秒保存，构造时校验范围。
     */
    private final long cleanupNanos;
    /**
     * Spring 管理的有界专用执行器。
     */
    private final AsyncTaskExecutor executor;
    /**
     * 流资源回收的用例协调入口。
     */
    private final SshTerminalStreamService streams;
    /**
     * 任务失败的最终脱敏诊断。
     */
    private final SshTerminalCleanupDiagnostics diagnostics;
    /**
     * 提交中、执行中及尚未观察的结果共同占用同一有界表。
     */
    private final Map<UUID, CleanupTask> tasks = new LinkedHashMap<>();

    /**
     * 创建共享协调器，复用现有清理执行器和后台预算。
     *
     * @param capacity       未消费任务记录上限
     * @param cleanupTimeout 单次后台清理预算
     * @param executor       专用执行器，拒绝时不得在调用线程执行
     * @param streams        流服务，唯一负责请求实际终端关闭
     * @param diagnostics    最终失败诊断
     * @throws NullPointerException     预算或依赖为空
     * @throws IllegalArgumentException 容量或预算非正
     * @throws ArithmeticException      预算无法表示为 long 纳秒
     */
    SshTerminalCleanupCoordinator(int capacity, Duration cleanupTimeout, AsyncTaskExecutor executor,
                                  SshTerminalStreamService streams, SshTerminalCleanupDiagnostics diagnostics) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Cleanup capacity must be positive");
        }
        this.cleanupNanos = Objects.requireNonNull(cleanupTimeout, "Cleanup timeout must not be null").toNanos();
        if (cleanupNanos <= 0) {
            throw new IllegalArgumentException("Cleanup timeout must be positive");
        }
        this.capacity = capacity;
        this.executor = Objects.requireNonNull(executor, "Cleanup executor must not be null");
        this.streams = Objects.requireNonNull(streams, "Stream service must not be null");
        this.diagnostics = Objects.requireNonNull(diagnostics, "Cleanup diagnostics must not be null");
    }

    /**
     * 请求正常后台清理，等待执行的耗时计入单次预算。
     *
     * @param reservation 原始流预留
     * @param reason      服务端关闭原因
     * @return 已提交时为 true；重复或满额时为 false
     * @throws RuntimeException 执行器拒绝或提交失败，保留原始原因
     */
    boolean submit(Reservation reservation, CloseReason reason) {
        return submit(reservation, reason, System.nanoTime(), cleanupNanos);
    }

    /**
     * 请求停机清理，工作线程执行前扣除同一次停止流程的耗时。
     *
     * @param reservation 原始流预留
     * @param started     全部停机操作共用的单调时钟起点
     * @param budgetNanos 全部流共用的正数纳秒预算
     * @return 已提交时为 true；重复、满额或预算耗尽时为 false
     */
    boolean submitShutdown(Reservation reservation, long started, long budgetNanos) {
        return submit(reservation, CloseReason.SHUTDOWN, started, budgetNanos);
    }

    private boolean submit(Reservation reservation, CloseReason reason, long started, long budgetNanos) {
        Objects.requireNonNull(reservation, "Stream reservation must not be null");
        Objects.requireNonNull(reason, "Cleanup reason must not be null");
        if (budgetNanos <= 0 || budgetNanos - (System.nanoTime() - started) <= 0) {
            return false;
        }
        CleanupTask task = new CleanupTask(reservation, reason, started, budgetNanos);
        synchronized (this) {
            if (tasks.containsKey(reservation.operationId()) || tasks.size() >= capacity) {
                return false;
            }
            tasks.put(reservation.operationId(), task);
        }
        try {
            executor.execute(task);
        } catch (RuntimeException | Error failure) {
            synchronized (this) {
                // 即使执行器在接收后异常返回，已开始的任务仍由本表持有。
                if (!task.started) {
                    tasks.remove(reservation.operationId(), task);
                }
            }
            throw failure;
        }
        return true;
    }

    /**
     * 在锁外观察已退出工作线程的结果，每份结果只由一个观察者处理。
     *
     * <p>清理异常在此诊断一次再移除任务；诊断本身发生故障时保留任务。
     * 一条记录观察失败仍处理其他记录，最后传播观察故障。中断保留标记。</p>
     *
     * @return 本次已消费的结果数
     * @throws RuntimeException 观察或诊断故障，原始原因继续传播
     */
    int collect() {
        List<CleanupTask> snapshot;
        synchronized (this) {
            snapshot = List.copyOf(tasks.values());
        }
        int consumed = 0;
        RuntimeException observationFailure = null;
        for (CleanupTask task : snapshot) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            synchronized (this) {
                if (tasks.get(task.reservation.operationId()) != task || !task.exited || task.observing) {
                    continue;
                }
                task.observing = true;
            }
            try {
                try {
                    task.get();
                } catch (ExecutionException failure) {
                    Throwable raw = failure.getCause() == null ? failure : failure.getCause();
                    diagnostics.recordAndGenerateErrorId(raw, task.reservation, task.reason);
                }
                synchronized (this) {
                    if (tasks.remove(task.reservation.operationId(), task)) {
                        consumed++;
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException failure) {
                if (observationFailure == null) {
                    observationFailure = failure;
                } else if (observationFailure != failure) {
                    observationFailure.addSuppressed(failure);
                }
            } finally {
                synchronized (this) {
                    task.observing = false;
                    notifyAll();
                }
            }
        }
        if (observationFailure != null) {
            throw observationFailure;
        }
        return consumed;
    }

    /**
     * @return 包含执行中和未消费结果的任务记录数
     */
    synchronized int size() {
        return tasks.size();
    }

    /**
     * 等待任一任务主体退出，供停机流程继续收集或提交剩余流。
     *
     * @param remainingNanos 当前共享剩余预算
     * @throws InterruptedException 由生命周期所有者恢复标记并报告未完成停止
     */
    synchronized void awaitProgress(long remainingNanos) throws InterruptedException {
        long started = System.nanoTime();
        long remaining = remainingNanos;
        while (!tasks.isEmpty() && tasks.values().stream().noneMatch(task -> task.exited)) {
            if (remaining <= 0) {
                return;
            }
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
            remaining = remainingNanos - (System.nanoTime() - started);
        }
    }

    /**
     * 完整任务在登记前创建；所有阶段状态由协调器监视器保护。
     */
    private final class CleanupTask extends FutureTask<Void> {
        private final Reservation reservation;
        private final CloseReason reason;
        private boolean started;
        private boolean exited;
        private boolean observing;

        private CleanupTask(Reservation reservation, CloseReason reason, long started, long budgetNanos) {
            super(() -> {
                long remaining = Math.min(cleanupNanos, budgetNanos - (System.nanoTime() - started));
                if (remaining <= 0) {
                    throw new TimeoutException("Terminal cleanup budget exhausted before execution");
                }
                streams.close(reservation, reason, Duration.ofNanos(remaining));
                return null;
            });
            this.reservation = reservation;
            this.reason = reason;
        }

        @Override
        public void run() {
            synchronized (SshTerminalCleanupCoordinator.this) {
                if (tasks.get(reservation.operationId()) != this || started) {
                    return;
                }
                started = true;
            }
            try {
                super.run();
            } finally {
                synchronized (SshTerminalCleanupCoordinator.this) {
                    exited = true;
                    SshTerminalCleanupCoordinator.this.notifyAll();
                }
            }
        }
    }
}
