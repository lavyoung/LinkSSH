package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 将单个终端输出流搬运到有界缓冲，继承缓冲的消费确认与背压规则。
 *
 * <p>流和缓冲由通道包装持有，本对象只借用，不负责关闭。
 * 每个实例仅允许运行一次；任务调度、取消及最终资源回收由通道包装负责。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class TerminalOutputPump implements Runnable {

    /**
     * 从 MINA 通道取得的合并输出流，不进行字符解码。
     */
    private final InputStream source;
    /**
     * 保存尚未确认的输出，并在满载时阻塞生产者。
     */
    private final TerminalOutputBuffer output;
    /**
     * 防止重复调度同一实例，导致并发读取并破坏输出顺序。
     */
    private final AtomicBoolean started = new AtomicBoolean();

    /**
     * 创建单次运行的输出搬运任务，不启动线程或读取流。
     *
     * @param source 通道包装拥有并负责关闭的输出流
     * @param output 通道包装拥有并负责关闭的有界缓冲
     * @throws NullPointerException 当流或缓冲为空时抛出
     */
    TerminalOutputPump(InputStream source, TerminalOutputBuffer output) {
        this.source = Objects.requireNonNull(source, "Terminal output source must not be null");
        this.output = Objects.requireNonNull(output, "Terminal output buffer must not be null");
    }

    /**
     * 连续读取并追加原始字节，正常 EOF 与技术故障分别通知缓冲。
     *
     * <p>缓冲满时等待确认，不继续从源流读取。临时数组在每次搬运及退出时
     * 清零。中断恢复线程标记；I/O 故障保留 cause，不伪装成正常 EOF。</p>
     *
     * @throws IllegalStateException 当同一实例被重复运行时抛出
     */
    @Override
    public void run() {
        if (!started.compareAndSet(false, true)) {
            throw new IllegalStateException("Terminal output pump can only run once");
        }

        byte[] batch = new byte[SshTerminalData.MAX_BYTES];
        try {
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Terminal output reading was interrupted");
                }

                int count = source.read(batch);
                if (count < 0) {
                    output.finish();
                    return;
                }
                if (count == 0) {
                    throw new IOException("Terminal output read made no progress");
                }

                try {
                    if (!output.append(batch, 0, count)) {
                        return;
                    }
                } finally {
                    Arrays.fill(batch, (byte) 0);
                }
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            output.fail(new IllegalStateException("Terminal output reading was interrupted", failure));
        } catch (IOException failure) {
            output.fail(new UncheckedIOException("Terminal output reading failed", failure));
        } catch (RuntimeException failure) {
            output.fail(failure);
        } finally {
            Arrays.fill(batch, (byte) 0);
        }
    }
}
