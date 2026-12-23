package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.common.future.CloseFuture;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 向单个 MINA Shell 写入有界原始输入，管理写入超时和任务回收。
 *
 * <p>最多一个写入操作，不排队、不重放。提交后发生失败或中断时，
 * 关闭本 Shell 并清理任务；父 SSH 连接由原所有者管理。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class TerminalInputWriter {

    private final ChannelShell channel;
    private final OutputStream sink;
    private final Duration cleanupTimeout;
    private final AtomicBoolean writing = new AtomicBoolean();
    private final Object lifecycle = new Object();
    private volatile boolean closed;
    private Thread worker;

    /**
     * 借用已打开 Shell 的输入流，不启动任务。
     *
     * @param channel        已打开的同步流模式 Shell
     * @param cleanupTimeout 失败后的独立正数清理预算
     * @throws NullPointerException     参数为空或 Shell 没有同步输入流时抛出
     * @throws IllegalArgumentException 清理预算非法或无法表示为纳秒时抛出
     */
    TerminalInputWriter(ChannelShell channel, Duration cleanupTimeout) {
        this.channel = Objects.requireNonNull(channel, "Terminal channel must not be null");
        DurationChecks.positiveNanos(cleanupTimeout, "Terminal input cleanup timeout");
        this.cleanupTimeout = cleanupTimeout;
        this.sink = Objects.requireNonNull(channel.getInvertedIn(), "Terminal input stream must not be null");
    }

    /**
     * 有界等待整块输入交给底层流，不表示命令已经完成。
     *
     * <p>调用方拥有 data，本对象只把独立副本交给工作线程。副本由该线程
     * 退出时清零，不能在超时后仍被读取时提前清零。失败清理可额外消耗
     * 独立的任务回收预算；该预算不强制打断 SDK 的同步关闭调用，
     * SDK 内部副本不在本对象的清零保证范围内。</p>
     *
     * @param data    调用期间保持打开、由调用方最终清理的输入块
     * @param timeout 正数写入等待预算
     * @return 完整写入、未接收本块的忙状态或终端不可用
     * @throws InterruptedException 写入等待被中断时传播，必要清理仍会执行
     * @throws RuntimeException     参数非法或技术故障时保留诊断原因
     */
    SshTerminalManagement.WriteResult write(SshTerminalData data, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(data, "Terminal input data must not be null");
        long budget = DurationChecks.positiveNanos(timeout, "Terminal input write timeout");
        int length = data.size();

        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Terminal input was interrupted before starting");
        }
        if (closed || !channel.isOpen()) {
            return SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE;
        }
        if (!writing.compareAndSet(false, true)) {
            return SshTerminalManagement.WriteResult.INPUT_BUSY;
        }

        long started = System.nanoTime();
        byte[] copy = null;
        boolean launched = false;

        try {
            byte[] owned = new byte[length];
            copy = owned;
            data.copyTo(owned, 0);

            FutureTask<SshTerminalManagement.WriteResult> task = new FutureTask<>(() -> {
                try {
                    if (closed || !channel.isOpen()) {
                        return SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE;
                    }
                    sink.write(owned);
                    sink.flush();
                    return SshTerminalManagement.WriteResult.WRITTEN;
                } finally {
                    Arrays.fill(owned, (byte) 0);
                }
            });

            Thread candidate = Thread.ofVirtual().name("linkssh-terminal-input").unstarted(task);

            synchronized (lifecycle) {
                if (closed || !channel.isOpen()) {
                    return SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE;
                }
                worker = candidate;
                candidate.start();
                launched = true;
            }

            try {
                long remaining = budget - (System.nanoTime() - started);
                if (remaining <= 0) {
                    throw new TimeoutException("Terminal input wait budget exhausted");
                }
                return task.get(remaining, TimeUnit.NANOSECONDS);
            } catch (TimeoutException timeoutFailure) {
                SocketTimeoutException failure = new SocketTimeoutException("Terminal input write timed out");
                failure.initCause(timeoutFailure);
                stopAfterFailure(failure, task);
                throw new UncheckedIOException("Terminal input write failed", failure);
            } catch (InterruptedException interrupted) {
                stopAfterFailure(interrupted, task);
                throw interrupted;
            } catch (ExecutionException failed) {
                Throwable failure = failed.getCause();
                stopAfterFailure(failure, task);

                if (failure instanceof IOException ioFailure) {
                    throw new UncheckedIOException("Terminal input write failed", ioFailure);
                }
                if (failure instanceof RuntimeException runtimeFailure) {
                    throw runtimeFailure;
                }
                if (failure instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("Terminal input write failed", failure);
            }
        } finally {
            if (!launched && copy != null) {
                Arrays.fill(copy, (byte) 0);
            }
            writing.set(false);
        }
    }

    /**
     * 停止接收输入，中断并有界等待工作线程退出，允许重复调用。
     *
     * <p>完整通道关闭时，调用方先关闭 Shell 唤醒 SDK 写入，再调用本方法。
     * 本方法不关闭借用流；任务未退出时明确报告超时，保留线程供再次清理。</p>
     *
     * @param timeout 正数回收等待预算
     * @throws InterruptedException 等待被中断时传播
     * @throws IOException          工作线程未在预算内退出时抛出
     * @throws RuntimeException     预算非法或工作线程尝试等待自身时抛出
     */
    void close(Duration timeout) throws IOException, InterruptedException {
        long budget = DurationChecks.positiveNanos(timeout, "Terminal input close timeout");
        long started = System.nanoTime();
        Thread active;

        synchronized (lifecycle) {
            closed = true;
            active = worker;
        }

        if (active == null) {
            return;
        }

        if (active == Thread.currentThread()) {
            throw new IllegalStateException("Terminal input worker cannot wait for itself");
        }

        active.interrupt();
        long remaining = budget - (System.nanoTime() - started);
        if (active.isAlive() && (remaining <= 0 || !active.join(Duration.ofNanos(remaining)))) {
            throw new IOException("Terminal input worker did not stop within budget");
        }
    }

    /**
     * 结果不确定时终止 Shell，保留清理失败和迟到的写入失败。
     */
    private void stopAfterFailure(Throwable failure, FutureTask<?> task) {
        long budget = DurationChecks.positiveNanos(cleanupTimeout, "Terminal input cleanup timeout");
        long started = System.nanoTime();

        Thread active;
        synchronized (lifecycle) {
            closed = true;
            active = worker;
        }

        if (active != null) {
            active.interrupt();
        }

        CloseFuture pending = null;
        try {
            pending = TerminalShellClose.begin(channel);
        } catch (RuntimeException | Error closeFailure) {
            if (closeFailure != failure) {
                failure.addSuppressed(closeFailure);
            }
        }

        try {
            long remaining = budget - (System.nanoTime() - started);
            close(Duration.ofNanos(Math.max(1L, remaining)));
        } catch (InterruptedException interrupted) {
            failure.addSuppressed(interrupted);
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException | Error cleanupFailure) {
            if (cleanupFailure != failure) {
                failure.addSuppressed(cleanupFailure);
            }
        }

        try {
            long remaining = budget - (System.nanoTime() - started);
            TerminalShellClose.awaitOrForce(channel, pending, remaining);
        } catch (IOException | RuntimeException | Error cleanupFailure) {
            if (cleanupFailure != failure) {
                failure.addSuppressed(cleanupFailure);
            }
        }

        if (task.isDone()) {
            try {
                task.get();
            } catch (ExecutionException lateFailure) {
                if (lateFailure.getCause() != failure) {
                    failure.addSuppressed(lateFailure.getCause());
                }
            } catch (InterruptedException interrupted) {
                failure.addSuppressed(interrupted);
                Thread.currentThread().interrupt();
            }
        }
    }
}
