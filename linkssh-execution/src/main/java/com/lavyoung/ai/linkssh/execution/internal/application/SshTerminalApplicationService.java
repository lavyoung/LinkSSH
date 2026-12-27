package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.*;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 编排人工终端的归属、通道操作与资源回收。
 *
 * <p>不处理传输协议或 SSH SDK。注册表只保护索引；
 * 同一通道的读写和关闭竞争由端口实现协调。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
public final class SshTerminalApplicationService implements SshTerminalManagement, AutoCloseable {

    /**
     * 查询带调用者归属约束的父 SSH 连接。
     */
    private final SshSessionManagement sessions;

    /**
     * 在现有 SSH 连接上管理终端通道。
     */
    private final SshTerminalPort terminals;

    /**
     * 保存打开占位、可信归属与活动通道句柄。
     */
    private final SshTerminalRegistry registry;

    /**
     * 失败补偿及正常结束后的资源关闭预算。
     */
    private final Duration cleanupTimeout;

    /**
     * 创建进程内共享的终端用例。
     *
     * @param sessions       父连接公开管理门面
     * @param terminals      内部终端通道端口
     * @param capacity       打开中与活动终端共同占用的容量，范围为 1 至 1024
     * @param cleanupTimeout 正数清理预算，必须能够表示为纳秒
     * @throws NullPointerException     当依赖或预算为空时抛出
     * @throws IllegalArgumentException 当容量或预算非法时抛出
     */
    public SshTerminalApplicationService(SshSessionManagement sessions, SshTerminalPort terminals,
                                         int capacity, Duration cleanupTimeout) {
        this.sessions = Objects.requireNonNull(sessions, "SSH session management must not be null");
        this.terminals = Objects.requireNonNull(terminals, "SSH terminal port must not be null");
        this.registry = new SshTerminalRegistry(capacity);
        DurationChecks.positiveNanos(cleanupTimeout, "Terminal cleanup timeout");
        this.cleanupTimeout = cleanupTimeout;
    }


    @Override
    public OpenResult open(OpenCommand command) throws InterruptedException {
        Objects.requireNonNull(command, "Terminal open command must not be null");
        if (!parentConnected(command)) {
            return OpenRejection.SESSION_NOT_AVAILABLE;
        }
        SshTerminalRegistry.ReservationResult result = registry.reserve(command.callerSessionId(), command.sessionId());
        if (result instanceof SshTerminalRegistry.Rejected(OpenRejection reason)) {
            return reason;
        }

        SshTerminalRegistry.Reservation reservation = (SshTerminalRegistry.Reservation) result;
        SshTerminalPort.Channel channel;

        try {
            Optional<SshTerminalPort.Channel> opened = Objects.requireNonNull(terminals.open(command.sessionId(), command.size(), command.timeout()));
            if (opened.isEmpty()) {
                registry.release(reservation);
                return OpenRejection.SESSION_NOT_AVAILABLE;
            }
            channel = opened.orElseThrow();
        } catch (InterruptedException | RuntimeException | Error failure) {
            // 尚未取得句柄，候选通道的回收由端口负责。
            registry.release(reservation);
            throw failure;
        }

        boolean available;
        try {
            // 停止期间拒绝登记；只有登记成功，才继续检查父连接。
            available = registry.register(reservation, channel) && parentConnected(command);
        } catch (RuntimeException | Error failure) {
            closeAfterFailure(reservation, channel, failure);
            throw failure;
        }

        if (!available) {
            // 先完成候选通道清理，再返回正常拒绝。
            // 清理失败时异常继续传播，不伪报资源已释放。
            closeResource(reservation, channel, cleanupTimeout);
            return OpenRejection.SESSION_NOT_AVAILABLE;
        }

        return new Opened(reservation.terminalId(), command.sessionId(), command.size());
    }

    @Override
    public WriteResult write(UUID callerSessionId, SshTerminalId terminalId, SshTerminalData data, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(data, "Terminal input data must not be null");
        DurationChecks.requirePositive(timeout, "Terminal timeout");

        // 确认借用的数据块尚未关闭，不复制或保存正文。
        data.size();

        return useChannel(callerSessionId, terminalId, WriteResult.TERMINAL_NOT_AVAILABLE,
            channel -> channel.write(data, timeout),
            result -> result == WriteResult.TERMINAL_NOT_AVAILABLE);
    }

    @Override
    public ReadResult read(UUID callerSessionId, SshTerminalId terminalId, long offset, int maxBytes, Duration timeout) throws InterruptedException {
        DurationChecks.requirePositive(timeout, "Terminal timeout");

        if (offset < 0 || maxBytes < 1 || maxBytes > SshTerminalData.MAX_BYTES) {
            throw new IllegalArgumentException("Terminal output position or block limit is invalid");
        }

        return useChannel(callerSessionId, terminalId, ReadState.TERMINAL_NOT_AVAILABLE,
            channel -> channel.read(offset, maxBytes, timeout),
            result -> result == ReadState.TERMINAL_NOT_AVAILABLE || result == ReadState.END_OF_STREAM);
    }

    @Override
    public ResizeResult resize(UUID callerSessionId, SshTerminalId terminalId, SshTerminalSize size, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(size, "Terminal size must not be null");
        DurationChecks.requirePositive(timeout, "Terminal timeout");

        return useChannel(callerSessionId, terminalId, ResizeResult.TERMINAL_NOT_AVAILABLE,
            channel -> channel.resize(size, timeout),
            result -> result == ResizeResult.TERMINAL_NOT_AVAILABLE);
    }

    @Override
    public void close(UUID callerSessionId, SshTerminalId terminalId, Duration timeout) throws InterruptedException {
        DurationChecks.requirePositive(timeout, "Terminal timeout");

        Optional<SshTerminalRegistry.Registration> found = registry.find(callerSessionId, terminalId);
        if (found.isPresent()) {
            SshTerminalRegistry.Registration registration = found.orElseThrow();
            closeResource(registration.reservation(), registration.channel(), timeout);
        }
    }

    /**
     * 停止接收新终端，关闭活动通道、重试上轮失败的候选清理并等待打开操作收尾。
     *
     * <p>通道关闭和打开操作收尾共享一次清理预算。
     * 一项关闭失败后继续清理其他资源，失败登记不提前移除。</p>
     *
     * <p>中断后继续执行预算内的必要清理，退出时恢复标记。
     * 严重错误优先传播，其他故障通过 suppressed 保留。</p>
     *
     * <p>等待超时会报告失败，不表示候选资源已经全部释放。
     * 本方法不关闭父 SSH 连接，也不能强制打断同步关闭调用。</p>
     *
     * @throws InterruptedException 清理被中断且没有其他主故障时抛出
     * @throws RuntimeException     清理失败或打开操作未及时收尾时抛出
     */
    @Override
    public void close() throws InterruptedException {
        long budget = DurationChecks.positiveNanos(cleanupTimeout, "Terminal shutdown timeout");
        long started = System.nanoTime();
        Throwable failure = null;
        boolean interrupted = Thread.interrupted();

        try {
            List<SshTerminalRegistry.Registration> snapshot = registry.beginShutdown();
            for (SshTerminalRegistry.Registration registration : snapshot) {
                interrupted |= Thread.interrupted();
                long remaining = budget - (System.nanoTime() - started);
                Duration timeout = Duration.ofNanos(Math.max(1L, remaining));

                try {
                    closeResource(registration.reservation(), registration.channel(), timeout);
                } catch (InterruptedException | RuntimeException | Error caught) {
                    if (caught instanceof InterruptedException) {
                        interrupted = true;
                    }
                    failure = mergeShutdownFailure(failure, caught);
                }
            }

            // 使用同一次剩余预算，等待打开路径完成候选通道补偿。
            while (true) {
                interrupted |= Thread.interrupted();
                long remaining = budget - (System.nanoTime() - started);

                try {
                    if (!registry.awaitOpenings(remaining)) {
                        failure = mergeShutdownFailure(failure,
                            new IllegalStateException("Terminal opening operations did not finish within shutdown budget"));
                    }
                    break;
                } catch (InterruptedException caught) {
                    interrupted = true;
                    failure = mergeShutdownFailure(failure, caught);
                    // 中断不重新分配预算，下一轮继续按剩余时间等待。
                } catch (RuntimeException | Error caught) {
                    failure = mergeShutdownFailure(failure, caught);
                    break;
                }
            }
            // 另一个线程的清理中断不代表当前停机线程被中断。
            for (Throwable cause : registry.candidateFailuresOutside(snapshot)) {
                Throwable reported = cause instanceof Error ? cause
                    : new IllegalStateException("Unpublished terminal channel cleanup failed", cause);
                failure = mergeShutdownFailure(failure, reported);
            }
        } finally {
            interrupted |= Thread.interrupted();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof InterruptedException interruption) {
            throw interruption;
        }
        if (failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        if (interrupted) {
            throw new InterruptedException("Terminal shutdown was interrupted");
        }
    }

    /**
     * 合并批量关闭与打开收尾阶段的故障。
     *
     * <p>优先保留严重错误作为主故障，其余情况下保留首个故障。
     * 同一异常对象不重复附加，避免自抑制。</p>
     *
     * @param existing 已有主故障；尚无故障时为空
     * @param incoming 本次捕获的非空故障
     * @return 后续继续传播的主故障
     */
    private static Throwable mergeShutdownFailure(
        Throwable existing, Throwable incoming) {
        if (existing == null) {
            return incoming;
        }
        if (existing == incoming) {
            return existing;
        }
        if (incoming instanceof Error && !(existing instanceof Error)) {
            incoming.addSuppressed(existing);
            return incoming;
        }
        existing.addSuppressed(incoming);
        return existing;
    }

    /**
     * 通过已有归属门面确认父连接可访问且已认证。
     *
     * <p>真实连接与通道打开的原子协调仍由适配器负责，
     * 二次状态查询不能代替底层资源协调。</p>
     */
    private boolean parentConnected(OpenCommand command) {
        return sessions.findStatus(command.callerSessionId(), command.sessionId())
            .filter(status -> status == SshSessionStatus.CONNECTED)
            .isPresent();
    }

    /**
     * 复用通道归属查找、操作调用与失败清理流程。
     *
     * <p>不持有通道锁等待读取，避免阻塞同时发生的按键输入。
     * 正常业务拒绝不自动重试。</p>
     */
    private <T> T useChannel(UUID callerSessionId, SshTerminalId terminalId, T unavailable, ChannelOperation<T> operation,
                             Predicate<T> ended) throws InterruptedException {
        Optional<SshTerminalRegistry.Registration> found = registry.find(callerSessionId, terminalId);
        if (found.isEmpty()) {
            return unavailable;
        }

        SshTerminalRegistry.Registration registration = found.orElseThrow();
        T result;
        try {
            result = Objects.requireNonNull(operation.apply(registration.channel()));
        } catch (InterruptedException | RuntimeException | Error failure) {
            closeAfterFailure(registration.reservation(), registration.channel(), failure);
            throw failure;
        }

        if (ended.test(result)) {
            closeResource(registration.reservation(), registration.channel(), cleanupTimeout);
        }

        return result;
    }

    /**
     * 实际关闭成功后才释放原登记。
     *
     * <p>关闭失败时保留已登记句柄及额度，不伪报资源已经释放。
     * 原对象身份检查避免迟到清理影响后来打开的终端。</p>
     */
    private void closeResource(SshTerminalRegistry.Reservation reservation, SshTerminalPort.Channel channel,
                               Duration timeout) throws InterruptedException {
        try {
            channel.close(timeout);
        } catch (InterruptedException | RuntimeException | Error failure) {
            registry.retainFailedCandidate(reservation, channel, failure);
            throw failure;
        }
        registry.closed(reservation, channel);
    }

    /**
     * 失败后回收通道，保留原始故障和清理故障。
     *
     * <p>补偿清理自身发生中断时恢复线程标记；
     * 原操作的中断异常继续交给上层边界处理。</p>
     */
    private void closeAfterFailure(SshTerminalRegistry.Reservation reservation, SshTerminalPort.Channel channel, Throwable t) {
        try {
            closeResource(reservation, channel, cleanupTimeout);
        } catch (InterruptedException cleanupFailure) {
            if (cleanupFailure != t) {
                t.addSuppressed(cleanupFailure);
            }
            Thread.currentThread().interrupt();
        } catch (RuntimeException | Error cleanupFailure) {
            if (cleanupFailure != t) {
                t.addSuppressed(cleanupFailure);
            }
        }
    }

    /**
     * 借用内部通道执行一次操作，允许传播中断。
     *
     * @param <T> 当前操作的结果类型
     */
    @FunctionalInterface
    private interface ChannelOperation<T> {

        T apply(SshTerminalPort.Channel channel) throws InterruptedException;
    }

}
