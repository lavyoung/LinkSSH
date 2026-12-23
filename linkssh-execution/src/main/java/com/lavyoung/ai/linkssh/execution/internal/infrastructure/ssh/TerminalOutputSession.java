package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Objects;

/**
 * 管理单个终端输出流、确认缓冲和读取线程的生命周期。
 *
 * <p>正常结束后保留尚未确认的尾部输出。主动关闭时释放缓冲、
 * 关闭输出流，并在剩余预算内等待读取线程退出。</p>
 *
 * <p>本类型只管理终端输出，不负责关闭父 SSH 连接。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class TerminalOutputSession {

    /**
     * 成功构造后接管的 MINA 通道输出流。
     */
    private final InputStream source;
    /**
     * 保存尚未被调用方确认消费的输出。
     */
    private final TerminalOutputBuffer output;
    /**
     * 执行输出泵的虚拟线程，用于取消和等待退出。
     */
    private final Thread reader;

    /**
     * 接管输出流，并启动一个读取任务。
     *
     * <p>构造成功后，由本对象负责关闭输出流；构造失败时，
     * 调用方仍负责关闭原始流和通道。</p>
     *
     * <p>输出流必须来自 MINA 通道。本实现依赖 MINA 管道流关闭时
     * 唤醒读取的行为，不用于任意外部输入流。</p>
     *
     * @param source   已打开通道的合并输出流
     * @param capacity 输出缓冲容量，范围为 1 字节至 1 MiB
     * @throws NullPointerException     输出流为空时抛出
     * @throws IllegalArgumentException 缓冲容量非法时抛出
     * @throws RuntimeException         读取线程无法启动时抛出
     */
    TerminalOutputSession(InputStream source, int capacity) {
        this.source = Objects.requireNonNull(source, "Terminal output source must not be null");
        this.output = new TerminalOutputBuffer(capacity);
        this.reader = Thread.ofVirtual().name("linkssh-terminal-output").unstarted(new TerminalOutputPump(source, output));

        try {
            reader.start();
        } catch (RuntimeException | Error failure) {
            output.close();
            throw failure;
        }
    }

    /**
     * 按确认位置读取输出。
     *
     * <p>成功返回的数据块由调用方关闭。关闭数据块只清理返回的副本，
     * 后续读取时提交的新 offset 才表示确认消费。</p>
     *
     * @param offset   下一字节位置，同时确认此前数据已消费
     * @param maxBytes 本次返回的最大字节数
     * @param timeout  正数读取等待预算
     * @return 输出块、结束状态或明确的读取状态
     * @throws InterruptedException 读取等待被中断时传播
     * @throws RuntimeException     参数非法或读取任务发生故障时抛出
     */
    SshTerminalManagement.ReadResult read(long offset, int maxBytes, Duration timeout) throws InterruptedException {
        return output.read(offset, maxBytes, timeout);
    }

    /**
     * 关闭输出资源，并有界等待读取线程退出。
     *
     * <p>允许重复调用。关闭顺序为：释放缓冲、关闭输出流、
     * 中断读取线程、按剩余预算等待退出。</p>
     *
     * <p>预算限制线程等待时间，不能强制打断任意
     * InputStream.close，因此仅用于 MINA 本地管道流。</p>
     *
     * @param timeout 正数关闭预算，必须能够表示为纳秒
     * @throws NullPointerException     关闭预算为空时抛出
     * @throws IllegalArgumentException 关闭预算非法或过大时抛出
     * @throws IllegalStateException    读取线程尝试等待自身时抛出
     * @throws InterruptedException     等待退出被中断时传播
     * @throws IOException              输出流关闭失败或读取线程未及时退出时抛出
     */
    void close(Duration timeout) throws IOException, InterruptedException {
        DurationChecks.requirePositive(timeout, "Terminal output close timeout");
        long budget;
        try {
            budget = timeout.toNanos();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Terminal output close timeout is too large", overflow);
        }

        if (Thread.currentThread() == reader) {
            throw new IllegalStateException("Terminal output reader cannot wait for itself");
        }

        long started = System.nanoTime();
        output.close();

        Throwable failure = null;
        try {
            source.close();
        } catch (IOException | RuntimeException | Error closeFailure) {
            failure = closeFailure;
        } finally {
            reader.interrupt();
        }

        try {
            long remaining = budget - (System.nanoTime() - started);
            if (reader.isAlive() && (remaining <= 0 || !reader.join(Duration.ofNanos(remaining)))) {
                IOException timeoutFailure = new IOException("Terminal output reader did not stop within budget");
                if (failure == null) {
                    failure = timeoutFailure;
                } else {
                    failure.addSuppressed(timeoutFailure);
                }
            }
        } catch (InterruptedException interrupted) {
            if (failure != null) {
                interrupted.addSuppressed(failure);
            }
            throw interrupted;
        }

        if (failure instanceof IOException ioFailure) {
            throw ioFailure;
        }
        if (failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        if (failure instanceof Error error) {
            throw error;
        }
    }

}
