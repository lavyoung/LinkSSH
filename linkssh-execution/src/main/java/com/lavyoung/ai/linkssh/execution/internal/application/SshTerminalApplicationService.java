package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.*;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;

import java.time.Duration;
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
public final class SshTerminalApplicationService implements SshTerminalManagement {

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
     * @param capacity       打开中与活动终端共同占用的容量，范围 1 至 1024
     * @param cleanupTimeout 补偿清理的正数等待预算
     * @throws NullPointerException     当依赖或预算为空时抛出
     * @throws IllegalArgumentException 当容量或预算非法时抛出
     */
    public SshTerminalApplicationService(SshSessionManagement sessions, SshTerminalPort terminals,
                                         int capacity, Duration cleanupTimeout) {
        this.sessions = Objects.requireNonNull(sessions, "SSH session management must not be null");
        this.terminals = Objects.requireNonNull(terminals, "SSH terminal port must not be null");
        this.registry = new SshTerminalRegistry(capacity);
        this.cleanupTimeout = DurationChecks.requirePositive(cleanupTimeout, "Terminal cleanup timeout");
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
            if (!registry.register(reservation, channel)) {
                throw new IllegalStateException("Terminal reservation is no longer current");
            }

            // 打开通道等待期间，父 SSH 连接可能已经断开。
            available = parentConnected(command);
        } catch (RuntimeException | Error failure) {
            closeAfterFailure(reservation, channel, failure);
            throw failure;
        }

        if (!available) {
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
        channel.close(timeout);
        registry.find(reservation.callerSessionId(), reservation.terminalId())
            .filter(current -> current.reservation() == reservation && current.channel() == channel)
            .ifPresent(registry::remove);
        registry.release(reservation);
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
