package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.common.future.CloseFuture;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * 统一 MINA Shell 的协议关闭与超时强制清理策略。
 *
 * <p>先请求协议关闭，让服务器回收远端 Shell；仅在关闭失败或等待
 * 预算耗尽时强制释放本地通道。所有调用都保留父 SSH 连接。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class TerminalShellClose {

    private TerminalShellClose() {
    }

    /**
     * 开始协议关闭，不在这里等待远端响应。
     *
     * @param channel 当前终端独占的已打开 Shell
     * @return 后续等待关闭结果的 Future
     * @throws RuntimeException 协议关闭启动失败时保留原因及强制清理故障
     */
    static CloseFuture begin(ChannelShell channel) {
        try {
            return channel.close(false);
        } catch (RuntimeException | Error failure) {
            forceAfterFailure(channel, failure);
            throw failure;
        }
    }

    /**
     * 使用调用方剩余预算等待协议关闭，失败时强制清理并报告失败。
     *
     * <p>不可中断等待保留中断标记，由调用方最终恢复并传播。
     * 强制清理不能保证终止远端进程，不能据此报告协议关闭成功。</p>
     *
     * @param channel        本次正在关闭的 Shell
     * @param pending        begin 返回的 Future；开始关闭已失败时可以为空
     * @param remainingNanos 剩余纳秒预算，非正数表示已耗尽
     * @throws IOException      未在预算内完成协议关闭时抛出
     * @throws RuntimeException SDK 等待失败时保留原因及强制清理故障
     */
    static void awaitOrForce(ChannelShell channel, CloseFuture pending, long remainingNanos) throws IOException {
        if (pending == null) {
            return;
        }

        try {
            if (pending.isClosed()) {
                return;
            }
            if (remainingNanos > 0 && pending.awaitUninterruptibly(remainingNanos, TimeUnit.NANOSECONDS) && pending.isClosed()) {
                return;
            }
        } catch (RuntimeException | Error failure) {
            forceAfterFailure(channel, failure);
            throw failure;
        }
        IOException failure = new IOException("Terminal Shell did not close within budget");
        forceAfterFailure(channel, failure);
        throw failure;
    }

    /**
     * 强制清理只作为失败补偿，补偿异常附加到原故障。
     */
    private static void forceAfterFailure(ChannelShell channel, Throwable failure) {
        try {
            channel.close(true);
        } catch (RuntimeException | Error t) {
            if (t != failure) {
                failure.addSuppressed(t);
            }
        }
    }
}
