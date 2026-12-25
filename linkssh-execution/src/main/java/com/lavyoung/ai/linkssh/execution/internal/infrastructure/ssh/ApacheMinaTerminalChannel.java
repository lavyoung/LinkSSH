package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.future.CloseFuture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 将一个已打开的 MINA Shell 包装为 Execution 内部终端句柄。
 *
 * <p>复用输入写入器和输出会话，不重新登录，也不关闭父 SSH 连接。
 * 构造成功后接管 Shell；构造失败时由调用方回收候选 Shell。</p>
 *
 * <p>创建本对象的端口适配器仍须接入父连接关闭及模块停止清理，
 * 不得只依赖客户端主动调用 close。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class ApacheMinaTerminalChannel implements SshTerminalPort.Channel {
    /**
     * 当前终端独占的 Shell，不包含对父连接的关闭权。
     */
    private final ChannelShell channel;
    /**
     * 管理有界输入、写入等待和不确定提交后的任务清理。
     */
    private final TerminalInputWriter input;
    /**
     * 管理输出确认缓冲和虚拟读取线程。
     */
    private final TerminalOutputSession output;
    /**
     * 只串行化尺寸请求，不阻塞输入和长轮询输出。
     */
    private final ReentrantLock resizing = new ReentrantLock();
    /**
     * 保证同一终端一次只有一个线程执行资源清理。
     *
     * <p>等待此锁的时间计入当前关闭调用的预算；
     * 与尺寸锁分离，不持有应用层注册表锁。</p>
     */
    private final ReentrantLock cleanupLock = new ReentrantLock();
    /**
     * 关闭开始后拒绝新的尺寸请求，清理失败时仍允许再次 close。
     */
    private volatile boolean closing;
    /**
     * 当前终端持有的父连接监听组件，尚未绑定时为空。
     *
     * <p>字段的安装与读取由当前对象的监视器保护。</p>
     */
    private TerminalParentCloseWatcher parentWatcher;

    /**
     * 接管已打开的同步流 Shell 并启动输出读取。
     *
     * @param channel        已完成 PTY/Shell 打开的候选通道
     * @param outputCapacity 输出确认缓冲容量，范围为 1 字节至 1 MiB
     * @param cleanupTimeout 输入失败后的独立正数清理预算
     * @throws NullPointerException     参数或通道流为空时抛出
     * @throws IllegalArgumentException 容量或清理预算非法时抛出
     * @throws IllegalStateException    Shell 尚未打开或已经关闭时抛出
     */
    ApacheMinaTerminalChannel(ChannelShell channel, int outputCapacity, Duration cleanupTimeout) {
        this.channel = Objects.requireNonNull(channel, "Terminal channel must not be null");
        if (!channel.isOpen()) {
            throw new IllegalStateException("Terminal channel must already be open");
        }
        this.input = new TerminalInputWriter(channel, cleanupTimeout);
        this.output = new TerminalOutputSession(channel.getInvertedOut(), outputCapacity);
    }

    /**
     * 保存并启动当前终端的父连接关闭监听。
     *
     * @param parent         当前 Shell 所属的实际父连接
     * @param cleanupTimeout 父连接关闭后的清理预算
     * @throws NullPointerException     参数为空时抛出
     * @throws IllegalArgumentException 清理预算非法时抛出
     * @throws IllegalStateException    已绑定或已经开始关闭时抛出
     * @throws RuntimeException         SDK 注册监听失败时传播
     */
    synchronized void watchParent(ClientSession parent, Duration cleanupTimeout) {
        Objects.requireNonNull(parent, "Terminal parent session must not be null");
        DurationChecks.positiveNanos(cleanupTimeout, "Parent terminal cleanup timeout");

        if (parentWatcher != null || closing) {
            throw new IllegalStateException("Terminal parent watcher cannot be installed");
        }

        // 先保存所有权，再启动；父连接可能已经关闭并立即触发通知。
        parentWatcher = new TerminalParentCloseWatcher(parent, this, cleanupTimeout);
        parentWatcher.start();
    }

    /**
     * 借用调用方数据并交给已有的单通道输入写入器。
     *
     * @param data    调用方最终负责清理的输入块
     * @param timeout 正数写入等待预算
     * @return 完整写入、忙或不可用状态
     * @throws InterruptedException 写入等待被中断时传播
     * @throws RuntimeException     参数非法或技术故障时保留原因
     */
    @Override
    public SshTerminalManagement.WriteResult write(SshTerminalData data, Duration timeout) throws InterruptedException {
        if (closing) {
            // 关闭分支也遵守参数与数据块生命周期校验契约。
            Objects.requireNonNull(data, "Terminal input data must not be null");
            DurationChecks.positiveNanos(timeout, "Terminal input write timeout");
            data.size();

            return SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE;
        }
        return input.write(data, timeout);
    }

    /**
     * 按消费确认位置读取输出，保留正常结束后的缓存尾部。
     *
     * @param offset   下一字节位置，同时确认此前输出
     * @param maxBytes 本次返回的字节数上限
     * @param timeout  正数读取等待预算
     * @return 输出块或明确读取状态，输出块由调用方关闭
     * @throws InterruptedException 读取等待被中断时传播
     * @throws RuntimeException     参数非法或输出故障时保留原因
     */
    @Override
    public SshTerminalManagement.ReadResult read(long offset, int maxBytes, Duration timeout) throws InterruptedException {
        return output.read(offset, maxBytes, timeout);
    }

    /**
     * 串行提交字符尺寸请求，不重新创建 Shell。
     *
     * <p>预算约束本地锁等待和提交前检查。MINA 此接口没有返回可等待的
     * 写入 Future，RESIZED 只表示本地调用完成，不表示服务器确认；
     * 不承诺该预算能强制打断 SDK 同步提交调用。</p>
     *
     * @param size    新字符列数与行数，像素尺寸固定为零
     * @param timeout 正数本地提交等待预算
     * @return 已提交或终端不可用
     * @throws InterruptedException 等待或提交前被中断时传播
     * @throws RuntimeException     参数非法、等待超时或 SDK 提交失败时抛出
     */
    @Override
    public SshTerminalManagement.ResizeResult resize(SshTerminalSize size, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(size, "Terminal size must not be null");
        long budget = DurationChecks.positiveNanos(timeout, "Terminal resize timeout");
        long started = System.nanoTime();

        if (!resizing.tryLock(budget, TimeUnit.NANOSECONDS)) {
            throw new UncheckedIOException(new SocketTimeoutException("Terminal resize wait timed out"));
        }

        try {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Terminal resize was interrupted before submission");
            }

            if (closing || !channel.isOpen()) {
                return SshTerminalManagement.ResizeResult.TERMINAL_NOT_AVAILABLE;
            }

            if (budget - (System.nanoTime() - started) <= 0) {
                throw new SocketTimeoutException("Terminal resize wait timed out");
            }
            channel.sendWindowChange(size.columns(), size.rows(), 0, 0);
            return SshTerminalManagement.ResizeResult.RESIZED;
        } catch (IOException failure) {
            throw new UncheckedIOException("Terminal resize submission failed", failure);
        } finally {
            resizing.unlock();
        }
    }

    /**
     * 关闭终端资源，并观察父连接后台清理任务的结果。
     *
     * <p>资源清理与后台任务等待共享一次预算。等待后台任务时，
     * 原有清理锁已经释放，避免阻塞同样需要取得该锁的清理线程。</p>
     *
     * <p>父连接清理线程只执行资源关闭，不等待自身退出。
     * 调用方关闭时负责解绑监听并观察任务结果。</p>
     *
     * @param timeout 正数关闭等待预算
     * @throws InterruptedException 关闭或等待被中断时传播并恢复标记
     * @throws RuntimeException     参数非法、清理失败或任务等待超时时抛出
     */
    @Override
    public void close(Duration timeout) throws InterruptedException {
        long budget = DurationChecks.positiveNanos(timeout, "Terminal close timeout");
        long started = System.nanoTime();
        boolean interrupted = Thread.interrupted();
        List<Throwable> failures = new ArrayList<>();

        TerminalParentCloseWatcher watcher;
        synchronized (this) {
            closing = true;
            watcher = parentWatcher;
        }

        try {
            closeChannel(remainingTimeout(budget, started));
        } catch (InterruptedException | RuntimeException | Error failure) {
            failures.add(failure);
        }

        interrupted |= Thread.interrupted();
        if (watcher != null && !watcher.isCleanupThread()) {
            try {
                watcher.detachAndAwait(remainingTimeout(budget, started));
            } catch (InterruptedException | RuntimeException | Error failure) {
                failures.add(failure);
            }
        }

        interrupted |= Thread.interrupted();
        if (interrupted && failures.stream().noneMatch(failure -> failure instanceof InterruptedException)) {
            failures.add(new InterruptedException("Terminal closing was interrupted"));
        }
        rethrowCloseFailures(failures);

    }

    /**
     * 串行关闭 Shell、输出和输入任务。
     *
     * <p>等待清理锁与各项资源清理共享本次预算。一项清理失败后，
     * 仍尝试其他资源。失败后允许再次调用。</p>
     *
     * <p>中断不能直接跳过必要清理；等待锁期间记录中断，
     * 预算允许时继续尝试，退出时恢复标记。</p>
     *
     * <p>预算不能强制打断 SDK 或本地流的同步 close 调用。
     * 竞争调用等待锁超时，不并发强制释放另一线程正在清理的资源。</p>
     *
     * @param timeout 正数关闭等待预算
     * @throws InterruptedException 清理或锁等待被中断时传播
     * @throws RuntimeException     参数非法、锁等待超时或资源清理失败时抛出
     */
    private void closeChannel(Duration timeout) throws InterruptedException {
        long budget = DurationChecks.positiveNanos(timeout, "Terminal channel close timeout");
        long started = System.nanoTime();
        boolean interrupted = Thread.interrupted();
        boolean acquired = false;
        closing = true;

        try {
            while (!acquired) {
                long remaining = budget - (System.nanoTime() - started);
                try {
                    acquired = cleanupLock.tryLock(Math.max(0, remaining), TimeUnit.NANOSECONDS);
                    if (!acquired) {
                        throw new UncheckedIOException(new SocketTimeoutException("Terminal cleanup lock wait timed out"));
                    }
                } catch (InterruptedException failure) {
                    interrupted = true;
                    if (budget - (System.nanoTime() - started) <= 0) {
                        throw failure;
                    }
                }
            }

            List<Throwable> failures = new ArrayList<>();
            if (interrupted) {
                failures.add(new InterruptedException(
                    "Terminal closing was interrupted"));
            }

            CloseFuture closed = null;
            try {
                closed = TerminalShellClose.begin(channel);
            } catch (RuntimeException | Error failure) {
                failures.add(failure);
            }

            try {
                output.close(remainingTimeout(budget, started));
            } catch (IOException | InterruptedException | RuntimeException | Error failure) {
                failures.add(failure);
            }

            try {
                input.close(remainingTimeout(budget, started));
            } catch (IOException | InterruptedException | RuntimeException | Error failure) {
                failures.add(failure);
            }

            try {
                long remaining = budget - (System.nanoTime() - started);
                TerminalShellClose.awaitOrForce(channel, closed, remaining);
            } catch (IOException | RuntimeException | Error failure) {
                failures.add(failure);
            }

            if (Thread.currentThread().isInterrupted()) {
                failures.add(new InterruptedException("Terminal closing was interrupted"));
            }

            rethrowCloseFailures(failures);
        } finally {
            if (acquired) {
                cleanupLock.unlock();
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 预算耗尽仍调用组件触发必要取消，最多提供一个纳秒的等待机会。
     */
    private static Duration remainingTimeout(long budget, long started) {
        return Duration.ofNanos(Math.max(1L, budget - (System.nanoTime() - started)));
    }

    /**
     * 优先传播 Error 或中断，其余以首个清理故障为主，保持完整诊断链。
     */
    private static void rethrowCloseFailures(List<Throwable> failures) throws InterruptedException {
        if (failures.isEmpty()) {
            return;
        }

        Throwable primary = failures.getFirst();
        for (Throwable failure : failures) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                if (!(primary instanceof Error)) {
                    primary = failure;
                }
            }
            if (failure instanceof Error) {
                primary = failure;
            }
        }

        for (Throwable failure : failures) {
            if (failure != primary) {
                primary.addSuppressed(failure);
            }
        }

        if (primary instanceof Error error) {
            throw error;
        }
        if (primary instanceof InterruptedException interrupted) {
            throw interrupted;
        }
        if (primary instanceof IOException ioFailure) {
            throw new UncheckedIOException("Terminal channel closing failed", ioFailure);
        }
        if (primary instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        throw new IllegalStateException("Terminal channel closing failed", primary);
    }
}
