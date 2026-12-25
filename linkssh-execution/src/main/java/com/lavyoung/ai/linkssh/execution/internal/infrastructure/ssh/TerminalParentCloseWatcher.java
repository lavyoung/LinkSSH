package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.future.CloseFuture;
import org.apache.sshd.common.future.SshFutureListener;

import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 监听一个实际父 SSH 连接，并跟踪其触发的终端清理任务。
 *
 * <p>构造时不注册监听。拥有者保存本组件后显式调用 start，
 * 防止父连接已经关闭时立即触发任务，却没有拥有者跟踪结果。</p>
 *
 * <p>只监听父连接，不监听 Shell 通道，因此不会因 Shell 正常退出
 * 而立即丢弃尚未消费的尾部输出。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class TerminalParentCloseWatcher {

    /**
     * 终端所属的实际连接对象，重连后不会指向新的连接。
     */
    private final ClientSession parent;
    /**
     * 清理任务调用的原始终端句柄，不包含本监听组件的等待流程。
     */
    private final SshTerminalPort.Channel terminal;
    /**
     * 后台任务执行终端清理时使用的正数预算。
     */
    private final Duration cleanupTimeout;
    /**
     * 保存任务执行或线程启动失败，必须由拥有者观察。
     */
    private final CompletableFuture<Void> completion = new CompletableFuture<>();
    /**
     * 每个组件最多启动一次的虚拟清理线程。
     */
    private final Thread worker;
    /**
     * 注册和解绑时使用同一个监听器对象。
     */
    private final SshFutureListener<CloseFuture> listener;

    /**
     * 是否已经注册监听，由当前对象的监视器保护。
     */
    private boolean watching;
    /**
     * 是否已经请求清理，由当前对象的监视器保护。
     */
    private boolean requested;
    /**
     * 解绑后拒绝迟到回调提交任务，由当前对象的监视器保护。
     */
    private boolean detached;

    /**
     * 创建尚未启动的监听组件。
     *
     * @param parent         终端所属的实际父连接
     * @param terminal       需要回收的原始终端句柄
     * @param cleanupTimeout 正数清理预算，必须能够表示为纳秒
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 清理预算非法时抛出
     */
    TerminalParentCloseWatcher(ClientSession parent, SshTerminalPort.Channel terminal, Duration cleanupTimeout) {
        this.parent = Objects.requireNonNull(parent, "Terminal parent session must not be null");
        this.terminal = Objects.requireNonNull(terminal, "Terminal channel must not be null");
        DurationChecks.positiveNanos(cleanupTimeout, "Parent terminal cleanup timeout");
        this.cleanupTimeout = cleanupTimeout;
        this.worker = Thread.ofVirtual().name("linkssh-terminal-parent-cleanup").unstarted(this::runCleanup);
        this.listener = future -> requestCleanup();
    }

    /**
     * 注册父连接关闭监听，重复调用不重复注册。
     *
     * <p>父连接已经关闭时，SDK 可以立即通知监听器。
     * 调用前拥有者必须已经保存本组件。</p>
     *
     * @throws IllegalStateException 本组件已经解绑时抛出
     * @throws RuntimeException      SDK 注册监听失败时传播
     */
    synchronized void start() {
        if (detached) {
            throw new IllegalStateException("Detached terminal parent watcher cannot restart");
        }
        if (watching) {
            return;
        }
        parent.addCloseFutureListener(listener);
        watching = true;
    }

    /**
     * 由 SDK 回调请求清理，不在回调线程等待资源关闭。
     *
     * <p>重复通知和解绑后的迟到通知均不启动新任务。
     * 线程启动失败也进入结果载体，供拥有者检查。</p>
     */
    private synchronized void requestCleanup() {
        if (detached || requested) {
            return;
        }
        requested = true;
        try {
            worker.start();
        } catch (RuntimeException | Error failure) {
            completion.completeExceptionally(failure);
        }
    }

    /**
     * 在虚拟线程中执行已有终端关闭流程，保留完整失败原因。
     */
    private void runCleanup() {
        try {
            terminal.close(cleanupTimeout);
            completion.complete(null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            completion.completeExceptionally(e);
        } catch (RuntimeException | Error throwable) {
            completion.completeExceptionally(throwable);
        }
    }

    /**
     * 判断当前调用是否来自本组件的清理线程。
     *
     * @return 当前线程是否为父连接清理线程
     */
    boolean isCleanupThread() {
        return Thread.currentThread() == worker;
    }

    /**
     * 停止接收关闭通知，并等待已经请求的清理任务退出。
     *
     * <p>本方法不主动关闭终端。主动关闭路径应自行关闭原始终端，
     * 再调用本方法解绑并观察后台任务结果。</p>
     *
     * <p>结果等待和线程退出共享一次预算。等待超时或调用者中断
     * 不取消已经运行的必要清理；拥有者仍须保留本组件以便再次等待。</p>
     *
     * @param timeout 正数等待预算，必须能够表示为纳秒
     * @throws InterruptedException  当前等待线程被中断时传播
     * @throws UncheckedIOException  清理任务未在预算内退出时抛出
     * @throws IllegalStateException 清理线程等待自身或后台发生受检异常时抛出
     * @throws RuntimeException      SDK 解绑或后台清理发生运行时故障时传播
     */
    void detachAndAwait(Duration timeout) throws InterruptedException {
        long budget = DurationChecks.positiveNanos(timeout, "Parent cleanup task wait timeout");
        long started = System.nanoTime();

        if (Thread.currentThread() == worker) {
            throw new IllegalStateException("Parent cleanup worker cannot wait for itself");
        }

        boolean waitRequired;
        synchronized (this) {
            detached = true;
            if (watching) {
                parent.removeCloseFutureListener(listener);
                watching = false;
            }
            waitRequired = requested;
        }

        if (!waitRequired) {
            return;
        }

        Throwable failure = null;
        try {
            long remaining = budget - (System.nanoTime() - started);
            try {
                completion.get(Math.max(0L, remaining), TimeUnit.NANOSECONDS);
            } catch (ExecutionException executionException) {
                failure = executionException.getCause();
            }

            remaining = budget - (System.nanoTime() - started);
            if (worker.isAlive() && (remaining <= 0 || !worker.join(Duration.ofNanos(remaining)))) {
                throw new TimeoutException("Parent cleanup worker did not terminate within budget");
            }
        } catch (TimeoutException timeoutFailure) {
            SocketTimeoutException timeoutException = new SocketTimeoutException("Terminal parent cleanup wait timed out");
            timeoutException.initCause(timeoutFailure);
            if (failure != null) {
                timeoutException.addSuppressed(failure);
            }
            throw new UncheckedIOException(timeoutException);
        } catch (InterruptedException interruption) {
            if (failure != null && failure != interruption) {
                interruption.addSuppressed(failure);
            }
            throw interruption;
        }

        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        if (failure != null) {
            throw new IllegalStateException("Terminal parent cleanup task failed", failure);
        }
    }

}
