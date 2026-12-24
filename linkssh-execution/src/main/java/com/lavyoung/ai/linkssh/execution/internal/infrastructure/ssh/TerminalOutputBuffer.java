package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;


import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;

import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 有界保留尚未确认消费的终端输出，满载时向输出读取任务施加背压。
 *
 * <p>返回数据不会立即删除；下一次 read 的 offset 才确认此前内容已消费。
 * 不执行网络操作，不解释字符编码，不记录输出正文。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class TerminalOutputBuffer implements AutoCloseable {

    /**
     * 固定环形存储，每个终端允许配置 1 字节至 1 MiB。
     */
    private final byte[] bytes;
    /**
     * 保证同一次追加的数据不与另一生产者交错。
     */
    private final ReentrantLock producer = new ReentrantLock();
    /**
     * 保护数组、位置、结束与故障状态，不包裹网络 I/O。
     */
    private final ReentrantLock lock = new ReentrantLock();
    /**
     * 数据到达、消费确认、关闭或故障都会唤醒等待方。
     */
    private final Condition changed = lock.newCondition();
    /**
     * 首期只允许一个读取请求，竞争请求不确认任何输出。
     */
    private final AtomicBoolean reading = new AtomicBoolean();
    /**
     * 尚未确认范围在环形数组中的起点。
     */
    private int head;
    /**
     * 尚未确认的字节数，包括已交付但未确认的数据。
     */
    private int size;
    /**
     * 尚未确认范围的绝对起始位置。
     */
    private long startOffset;
    /**
     * 曾经交付给消费方的最大 nextOffset。
     */
    private long deliveredOffset;
    /**
     * 正常输出结束，仍须交付并确认缓存尾部。
     */
    private boolean ended;
    /**
     * 主动关闭后停止交付数据。
     */
    private boolean closed;
    /**
     * 保留首个技术故障，禁止伪装成正常 EOF。
     */
    private RuntimeException failure;

    /**
     * 创建固定容量缓冲。
     *
     * @param capacity 单终端字节容量，范围为 1 至 1048576
     * @throws IllegalArgumentException 当容量超出范围时抛出
     */
    TerminalOutputBuffer(int capacity) {
        this.bytes = new byte[requireCapacity(capacity)];
    }

    /**
     * 校验单终端输出缓冲容量，供同包适配器提前检查配置。
     *
     * <p>只校验数值，不分配缓冲，也不打开网络资源。</p>
     *
     * @param capacity 待校验的字节容量
     * @return 校验通过的原容量
     * @throws IllegalArgumentException 当容量不在 1 字节至 1 MiB 范围内时抛出
     */
    static int requireCapacity(int capacity) {
        if (capacity < 1 || capacity > 1024 * 1024) {
            throw new IllegalArgumentException("Terminal output capacity must be between 1 byte and 1 MiB");
        }
        return capacity;
    }

    /**
     * 追加远端输出，缓存满时等待消费确认或关闭，不丢弃旧数据。
     *
     * @param source 借用的输出数组，调用方保持不变并最终负责清理
     * @param offset 源数组起点
     * @param length 有效字节数，允许零长度
     * @return 全部追加完成时为 true；主动关闭使追加终止时为 false
     * @throws NullPointerException      当源数组为空时抛出
     * @throws IndexOutOfBoundsException 当数组范围非法时抛出
     * @throws InterruptedException      等待被中断时传播
     * @throws RuntimeException          缓冲已经故障或正常结束后仍追加时抛出
     */
    boolean append(byte[] source, int offset, int length) throws InterruptedException {
        Objects.requireNonNull(source, "Terminal output source must not be null");
        Objects.checkFromIndexSize(offset, length, source.length);

        producer.lockInterruptibly();
        try {
            lock.lockInterruptibly();
            try {
                int consumed = 0;

                while (consumed < length) {
                    while (!closed && failure == null && !ended && size == bytes.length) {
                        changed.await();
                    }

                    if (closed) {
                        return false;
                    }

                    if (failure != null) {
                        throw failure;
                    }

                    if (ended) {
                        throw new IllegalStateException("Terminal output has already ended");
                    }

                    int tail = (head + size) % bytes.length;
                    int count = Math.min(length - consumed, Math.min(bytes.length - size, bytes.length - tail));

                    // 在写入前检查绝对位置溢出，不能让位置回绕。
                    Math.addExact(startOffset, (long) size + count);

                    System.arraycopy(source, offset + consumed, bytes, tail, count);
                    size += count;
                    consumed += count;
                    changed.signalAll();
                }

                return true;
            } finally {
                lock.unlock();
            }
        } finally {
            producer.unlock();
        }
    }

    /**
     * 确认此前输出并读取未确认数据，相同位置可以重复读取。
     *
     * @param offset   下一字节位置，同时确认此前数据已消费
     * @param maxBytes 本次返回上限，范围 1 至 SshTerminalData.MAX_BYTES
     * @param timeout  等待预算，必须为正且可表示为纳秒
     * @return 输出、空闲、正常结束或明确拒绝；Output 由调用方关闭
     * @throws NullPointerException     当等待预算为空时抛出
     * @throws IllegalArgumentException 当位置、字节上限或预算非法时抛出
     * @throws InterruptedException     等待被中断时传播
     * @throws RuntimeException         保留的技术故障原样传播
     */
    SshTerminalManagement.ReadResult read(long offset, int maxBytes, Duration timeout) throws InterruptedException {
        long budget = DurationChecks.positiveNanos(timeout, "Terminal output read timeout");
        if (offset < 0 || maxBytes < 1 || maxBytes > SshTerminalData.MAX_BYTES) {
            throw new IllegalArgumentException("Terminal output position or block limit is invalid");
        }
        long started = System.nanoTime();

        if (!reading.compareAndSet(false, true)) {
            return SshTerminalManagement.ReadState.READ_BUSY;
        }

        try {
            if (!lock.tryLock(budget, TimeUnit.NANOSECONDS)) {
                return SshTerminalManagement.ReadState.IDLE;
            }

            try {
                if (closed) {
                    return SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE;
                }

                if (failure != null) {
                    throw failure;
                }

                if (offset < startOffset || offset > deliveredOffset) {
                    return SshTerminalManagement.ReadState.OFFSET_NOT_AVAILABLE;
                }

                acknowledge(offset);

                while (size == 0 && !ended && !closed && failure == null) {
                    long remaining = budget - (System.nanoTime() - started);

                    if (remaining <= 0) {
                        return SshTerminalManagement.ReadState.IDLE;
                    }

                    changed.awaitNanos(remaining);
                }

                if (closed) {
                    return SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE;
                }
                if (failure != null) {
                    throw failure;
                }
                if (size == 0) {
                    return SshTerminalManagement.ReadState.END_OF_STREAM;
                }
                return snapshot(Math.min(size, maxBytes));
            } finally {
                lock.unlock();
            }
        } finally {
            reading.set(false);
        }
    }

    /**
     * 标记正常 EOF，缓存尾部全部确认前仍返回输出。
     */
    void finish() {
        lock.lock();
        try {
            ended = true;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 保存首个技术故障并清除缓存，唤醒等待方。
     *
     * @param cause 含诊断原因的内部技术异常，不直接输出到日志或协议
     * @throws NullPointerException 当异常为空时抛出
     */
    void fail(RuntimeException cause) {
        Objects.requireNonNull(cause, "Terminal output failure must not be null");
        lock.lock();
        try {
            if (!closed && failure == null) {
                failure = cause;
                Arrays.fill(bytes, (byte) 0);
                size = 0;
            }
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            closed = true;
            Arrays.fill(bytes, (byte) 0);
            size = 0;
            failure = null;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 在锁内释放消费方明确确认的前缀，并逐字节清零。
     */
    private void acknowledge(long offset) {
        int count = (int) (offset - startOffset);

        for (int index = 0; index < count; index++) {
            bytes[(head + index) % bytes.length] = 0;
        }

        head = (head + count) % bytes.length;
        size -= count;
        startOffset = offset;

        if (count > 0) {
            changed.signalAll();
        }
    }

    private SshTerminalManagement.ReadResult snapshot(int count) {
        byte[] copy = new byte[count];

        try {
            int first = Math.min(count, bytes.length - head);
            System.arraycopy(bytes, head, copy, 0, first);
            System.arraycopy(bytes, 0, copy, first, count - first);

            SshTerminalData data = SshTerminalData.copyOf(copy, 0, count);
            long nextOffset = startOffset + count;

            SshTerminalManagement.Output output =
                new SshTerminalManagement.Output(startOffset, nextOffset, data);

            deliveredOffset = Math.max(deliveredOffset, nextOffset);
            return output;
        } finally {
            Arrays.fill(copy, (byte) 0);
        }
    }
}
