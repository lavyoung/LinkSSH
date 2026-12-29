package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.jspecify.annotations.Nullable;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.TaskScheduler;

import java.time.Duration;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 集中管理流的周期检查和共享预算停机。
 *
 * <p>使用 Spring 调度与生命周期，不在调度线程执行 SSH 清理。自动启动暂时关闭，
 * HTTP/WS 接线及联合停机预算验收后才启用；停止不成功时保留资源登记。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStreamLifecycle implements SmartLifecycle {
    /**
     * 流状态及资源额度的唯一登记。
     */
    private final SshTerminalStreamRegistry registry;
    /**
     * 清理任务及结果的唯一所有者。
     */
    private final SshTerminalCleanupCoordinator cleanup;
    /**
     * Spring 管理的轻量周期调度器。
     */
    private final TaskScheduler scheduler;
    /**
     * 提交、全局故障及未完成停止的诊断。
     */
    private final SshTerminalCleanupDiagnostics diagnostics;
    /**
     * 固定延迟检查周期。
     */
    private final Duration interval;
    /**
     * 全部流共用的停止纳秒预算。
     */
    private final long shutdownNanos;
    /**
     * 检查与停止排空互斥，锁等待计入总停止预算。
     */
    private final ReentrantLock checking = new ReentrantLock();
    /**
     * 是否接受周期检查，跨线程可见。
     */
    private volatile boolean running;
    /**
     * 已封闭登记后禁止重新启动。
     */
    private volatile boolean stopped;
    /**
     * 是否已确认流与任务均排空，区别于生命周期停止标记。
     */
    private volatile boolean shutdownComplete;
    /**
     * 当前唯一周期任务，仅在启停同步方法中替换。
     */
    private @Nullable ScheduledFuture<?> periodic;

    /**
     * 创建生命周期所有者，不自动创建任务。
     *
     * @param registry    流资源登记
     * @param cleanup     有界清理协调器
     * @param scheduler   专用检查调度器
     * @param diagnostics 脱敏诊断
     * @param properties  已校验的周期与共享停止预算
     */
    SshTerminalStreamLifecycle(SshTerminalStreamRegistry registry, SshTerminalCleanupCoordinator cleanup,
                               TaskScheduler scheduler, SshTerminalCleanupDiagnostics diagnostics,
                               SshTerminalStreamProperties properties) {
        this.registry = Objects.requireNonNull(registry, "Stream registry must not be null");
        this.cleanup = Objects.requireNonNull(cleanup, "Cleanup coordinator must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "Check scheduler must not be null");
        this.diagnostics = Objects.requireNonNull(diagnostics, "Cleanup diagnostics must not be null");
        Objects.requireNonNull(properties, "Stream properties must not be null");
        this.interval = properties.checkInterval();
        this.shutdownNanos = properties.shutdownTimeout().toNanos();
        if (interval.toNanos() <= 0 || shutdownNanos <= 0) {
            throw new IllegalArgumentException("Stream lifecycle durations must be positive");
        }
    }

    @Override
    public boolean isAutoStartup() {
        return false;
    }

    @Override
    public int getPhase() {
        return 100;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * 显式启动单个固定延迟任务；封闭后的注册表不能重新启动。
     */
    @Override
    public synchronized void start() {
        if (stopped) {
            throw new IllegalStateException("Stopped terminal streams cannot restart");
        }
        if (running) {
            return;
        }
        running = true;
        try {
            periodic = scheduler.scheduleWithFixedDelay(this::check, interval);
        } catch (RuntimeException | Error failure) {
            running = false;
            throw failure;
        }
    }

    /**
     * 执行一轮非阻塞检查，重复失败在最终处理点诊断，清理结果由协调器处理。
     */
    void check() {
        if (!running || !checking.tryLock()) {
            return;
        }
        try {
            cleanup.collect();
            for (Reservation reservation : registry.findAttachTimeoutCandidates()) {
                if (!running || Thread.currentThread().isInterrupted()) {
                    break;
                }
                try {
                    cleanup.submit(reservation, CloseReason.ATTACH_TIMEOUT);
                } catch (RuntimeException failure) {
                    diagnostics.recordCheckFailure(failure, reservation, CloseReason.ATTACH_TIMEOUT);
                }
            }
        } catch (RuntimeException failure) {
            diagnostics.recordLifecycleFailure(failure);
        } finally {
            checking.unlock();
        }
    }

    /**
     * 先封闭登记，取消后续检查，再在同一个预算内触发和等待清理。
     *
     * <p>每条流最多接收一次本轮停机清理。已有任务先等待并观察，失败后才允许这次
     * 停机尝试；本轮失败不无限重试。打开中的流仍由打开补偿收尾。</p>
     */
    @Override
    public synchronized void stop() {
        if (stopped) {
            return;
        }
        long started = System.nanoTime();
        stopped = true;
        running = false;
        registry.beginShutdown();
        if (periodic != null) {
            periodic.cancel(false);
        }
        boolean acquired = false;
        try {
            acquired = checking.tryLock(remaining(started), TimeUnit.NANOSECONDS);
            if (acquired) {
                drain(started);
                shutdownComplete = registry.size() == 0 && cleanup.size() == 0;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            diagnostics.recordLifecycleFailure(failure);
        } finally {
            if (acquired) {
                checking.unlock();
            }
            if (!shutdownComplete) {
                diagnostics.shutdownIncomplete(registry.size(), cleanup.size());
            }
        }
    }

    private void drain(long started) throws InterruptedException {
        Set<UUID> attempted = new HashSet<>();
        while (remaining(started) > 0) {
            cleanup.collect();
            for (Reservation reservation : registry.beginShutdown()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Terminal stream shutdown interrupted");
                }
                if (remaining(started) <= 0) {
                    return;
                }
                if (!attempted.contains(reservation.operationId())) {
                    try {
                        if (cleanup.submitShutdown(reservation, started, shutdownNanos)) {
                            attempted.add(reservation.operationId());
                        }
                    } catch (RuntimeException failure) {
                        attempted.add(reservation.operationId());
                        diagnostics.recordCheckFailure(failure, reservation, CloseReason.SHUTDOWN);
                    }
                }
            }
            if (cleanup.size() > 0) {
                cleanup.awaitProgress(remaining(started));
            } else {
                // 包括迟到打开的补偿与失败登记；超时不主动释放。
                registry.awaitEmpty(remaining(started));
                return;
            }
        }
    }

    private long remaining(long started) {
        return Math.max(0, shutdownNanos - (System.nanoTime() - started));
    }

    /**
     * @return 本次停止确认所有流登记与任务结果均已清空
     */
    boolean isShutdownComplete() {
        return shutdownComplete;
    }

    @Override
    public void stop(Runnable callback) {
        try {
            stop();
        } finally {
            callback.run();
        }
    }
}
