package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.future.CloseFuture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * 将现有 SSH 连接上的 Shell 打开能力适配为内部终端端口。
 *
 * <p>不重新登录、不解析凭据。候选 Shell 成功包装后，
 * 通过端口句柄将清理责任交给应用层；包装失败则回收候选 Shell。</p>
 *
 * <p>当前完成打开与失败补偿。父连接关闭、自然结束及模块停止的
 * 生命周期接线与验证完成后，才能装配到运行中的应用。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class ApacheMinaTerminalAdapter implements SshTerminalPort {

    /**
     * 持有已认证连接，并协调 Shell 打开与连接替换、断开。
     */
    private final ApacheMinaSshSessionAdapter sessions;
    /**
     * 每个终端独立使用的输出确认缓冲容量，单位为字节。
     */
    private final int outputCapacity;
    /**
     * 包装失败及通道内部失败后的清理等待预算。
     */
    private final Duration cleanupTimeout;

    /**
     * 创建终端端口适配器，不打开连接或分配终端缓冲。
     *
     * @param sessions       现有 SSH 会话适配器
     * @param outputCapacity 单终端输出缓冲容量，范围为 1 字节至 1 MiB
     * @param cleanupTimeout 正数清理预算，必须能够表示为纳秒
     * @throws NullPointerException     当会话适配器或清理预算为空时抛出
     * @throws IllegalArgumentException 当容量或清理预算非法时抛出
     */
    ApacheMinaTerminalAdapter(ApacheMinaSshSessionAdapter sessions, int outputCapacity, Duration cleanupTimeout) {
        this.sessions = Objects.requireNonNull(sessions, "SSH session adapter must not be null");
        this.outputCapacity = TerminalOutputBuffer.requireCapacity(outputCapacity);
        DurationChecks.positiveNanos(cleanupTimeout, "Terminal cleanup timeout");
        this.cleanupTimeout = cleanupTimeout;
    }

    /**
     * 打开终端并绑定实际父连接的关闭监听。
     *
     * @param sessionId 已由应用层校验归属的父连接标识
     * @param size      初始字符尺寸
     * @param timeout   正数打开等待预算
     * @return 新终端句柄；父连接不可用时为空
     * @throws NullPointerException     参数或实际父连接为空时抛出
     * @throws IllegalArgumentException 等待预算非法时抛出
     * @throws InterruptedException     打开或补偿清理被中断时传播
     * @throws UncheckedIOException     Shell 打开发生 I/O 故障时保留原因
     * @throws RuntimeException         包装、绑定或清理失败时保留诊断原因
     */
    @Override
    public Optional<Channel> open(SshSessionId sessionId, SshTerminalSize size, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(sessionId, "SSH session id must not be null");
        Objects.requireNonNull(size, "Terminal size must not be null");
        DurationChecks.requirePositive(timeout, "Terminal open timeout");

        Optional<ChannelShell> opened;
        try {
            opened = sessions.openShell(sessionId, size, timeout);
        } catch (IOException failure) {
            throw new UncheckedIOException("SSH terminal opening failed", failure);
        }

        if (opened.isEmpty()) {
            return Optional.empty();
        }

        ChannelShell shell = opened.orElseThrow();
        ApacheMinaTerminalChannel terminal;
        try {
            terminal = new ApacheMinaTerminalChannel(shell, outputCapacity, cleanupTimeout);
        } catch (RuntimeException | Error failure) {
            closeAfterFailure(shell, failure);
            throw failure;
        }

        boolean available;
        try {
            ClientSession parent = Objects.requireNonNull(shell.getClientSession(), "Opened Shell parent session must not be null");
            terminal.watchParent(parent, cleanupTimeout);
            available = parent.isOpen() && parent.isAuthenticated();
        } catch (RuntimeException | Error failure) {
            closeAfterFailure(terminal, failure);
            throw failure;
        }

        if (!available) {
            terminal.close(cleanupTimeout);
            return Optional.empty();
        }

        return Optional.of(terminal);
    }

    /**
     * 回收尚未成功包装的 Shell，清理失败附加到原始故障。
     *
     * <p>复用协议关闭及超时强制清理策略，不关闭父 SSH 连接。
     * 等待保留线程中断标记，不用清理故障覆盖原始故障。</p>
     *
     * @param shell 本次打开但尚未交付的候选 Shell
     * @param error 需要继续传播的原始故障
     */
    private void closeAfterFailure(ChannelShell shell, Throwable error) {
        long started = System.nanoTime();
        try {
            CloseFuture pending = TerminalShellClose.begin(shell);
            long remaining = cleanupTimeout.toNanos() - (System.nanoTime() - started);
            TerminalShellClose.awaitOrForce(shell, pending, remaining);
        } catch (IOException | RuntimeException | Error e) {
            if (e != error) {
                error.addSuppressed(e);
            }
        }
    }

    /**
     * 回收已经接管 Shell 的完整终端，保留原故障及补偿故障。
     *
     * @param terminal 已拥有输出任务及可能已绑定监听器的终端
     * @param failure  需要继续传播的原始故障
     */
    private void closeAfterFailure(ApacheMinaTerminalChannel terminal, Throwable failure) {
        try {
            terminal.close(cleanupTimeout);
        } catch (InterruptedException cleanupFailure) {
            if (cleanupFailure != failure) {
                failure.addSuppressed(cleanupFailure);
            }
            Thread.currentThread().interrupt();
        } catch (RuntimeException | Error cleanupFailure) {
            if (cleanupFailure != failure) {
                failure.addSuppressed(cleanupFailure);
            }
        }
    }
}
