package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端输出的确认消费、容量背压及结束时的资源清理。
 *
 * <p>只使用本进程虚拟线程和合成字节，不连接 SSH 或读取真实终端内容。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class TerminalOutputBufferTest {
    private static final Duration WAIT = Duration.ofSeconds(3);

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 1048577})
    void shouldRejectCapacityOutsideProductBounds(int capacity) {
        assertThrows(IllegalArgumentException.class, () -> new TerminalOutputBuffer(capacity));
    }

    @Test
    void shouldValidateReadAndAppendArgumentsBeforeChangingState() throws Exception {
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            assertThrows(NullPointerException.class, () -> buffer.append(null, 0, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> buffer.append(new byte[2], 1, 2));
            assertThrows(IllegalArgumentException.class, () -> buffer.read(-1, 1, WAIT));
            assertThrows(IllegalArgumentException.class, () -> buffer.read(0, 0, WAIT));
            assertThrows(IllegalArgumentException.class, () -> buffer.read(0, SshTerminalData.MAX_BYTES + 1, WAIT));
            assertThrows(NullPointerException.class, () -> buffer.read(0, 1, null));
            assertThrows(IllegalArgumentException.class, () -> buffer.read(0, 1, Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> buffer.read(0, 1, Duration.ofNanos(-1)));
            assertThrows(IllegalArgumentException.class, () -> buffer.read(0, 1, Duration.ofSeconds(Long.MAX_VALUE)));
            assertEquals(SshTerminalManagement.ReadState.IDLE, buffer.read(0, 1, Duration.ofMillis(2)));
            assertTrue(buffer.append(new byte[0], 0, 0));
        }
    }

    @Test
    void shouldCopyOnlyRequestedSourceRangeAndReplayUntilAcknowledgment() throws Exception {
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            byte[] source = {9, 1, 2, 3, 9};
            assertTrue(buffer.append(source, 1, 3));
            Arrays.fill(source, (byte) 0);
            assertOutput(buffer, 0, 2, new byte[]{1, 2});
            assertOutput(buffer, 0, 2, new byte[]{1, 2});
            assertOutput(buffer, 2, 4, new byte[]{3});
            assertEquals(SshTerminalManagement.ReadState.OFFSET_NOT_AVAILABLE, buffer.read(0, 4, WAIT));
        }
    }

    @Test
    void shouldRejectSkippingUndeliveredOutputWithoutConsumingIt() throws Exception {
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            buffer.append(new byte[]{1, 2, 3, 4}, 0, 4);
            assertEquals(SshTerminalManagement.ReadState.OFFSET_NOT_AVAILABLE, buffer.read(1, 4, WAIT));
            assertOutput(buffer, 0, 2, new byte[]{1, 2});
            assertEquals(SshTerminalManagement.ReadState.OFFSET_NOT_AVAILABLE, buffer.read(3, 4, WAIT));
            assertOutput(buffer, 0, 4, new byte[]{1, 2, 3, 4});
        }
    }

    @Test
    void shouldClearAcknowledgedPrefixAndRetainUnacknowledgedSuffix() throws Exception {
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            buffer.append(new byte[]{1, 2, 3, 4}, 0, 4);
            assertOutput(buffer, 0, 2, new byte[]{1, 2});
            assertOutput(buffer, 2, 2, new byte[]{3, 4});
            assertArrayEquals(new byte[]{0, 0, 3, 4}, storage(buffer));
        }
    }

    @Test
    void shouldCopyOutputAcrossRingBoundary() throws Exception {
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            buffer.append(new byte[]{1, 2, 3, 4}, 0, 4);
            assertOutput(buffer, 0, 3, new byte[]{1, 2, 3});
            assertOutput(buffer, 3, 4, new byte[]{4});
            buffer.append(new byte[]{5, 6, 7}, 0, 3);
            assertOutput(buffer, 3, 4, new byte[]{4, 5, 6, 7});
        }
    }

    @Test
    void shouldDeliverAndReplayTailBeforeNormalEndOfStream() throws Exception {
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            buffer.append(new byte[]{1, 2}, 0, 2);
            buffer.finish();
            buffer.finish();
            assertOutput(buffer, 0, 4, new byte[]{1, 2});
            assertOutput(buffer, 0, 4, new byte[]{1, 2});
            assertEquals(SshTerminalManagement.ReadState.END_OF_STREAM, buffer.read(2, 4, WAIT));
            assertEquals(SshTerminalManagement.ReadState.END_OF_STREAM, buffer.read(2, 4, WAIT));
            assertThrows(IllegalStateException.class, () -> buffer.append(new byte[]{3}, 0, 1));
        }
    }

    @Test
    void shouldPreserveFirstFailureInsteadOfReportingNormalEof() throws Exception {
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            buffer.append(new byte[]{1, 2}, 0, 2);
            IllegalStateException primary = new IllegalStateException("Simulated output failure");
            buffer.fail(primary);
            buffer.fail(new IllegalStateException("Simulated secondary failure"));
            buffer.finish();
            assertArrayEquals(new byte[4], storage(buffer));
            assertSame(primary, assertThrows(IllegalStateException.class, () -> buffer.read(0, 4, WAIT)));
            assertSame(primary, assertThrows(IllegalStateException.class, () -> buffer.append(new byte[]{3}, 0, 1)));
        }
    }

    @Test
    void shouldClearStorageAndMakeRepeatedCloseSafe() throws Exception {
        TerminalOutputBuffer buffer = new TerminalOutputBuffer(4);
        try {
            buffer.append(new byte[]{1, 2, 3, 4}, 0, 4);
            buffer.close();
            buffer.close();
            assertArrayEquals(new byte[4], storage(buffer));
            assertFalse(buffer.append(new byte[]{5}, 0, 1));
            assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, buffer.read(0, 4, WAIT));
        } finally {
            buffer.close();
        }
    }

    @Test
    void shouldKeepProducerBlockedUntilConfirmationNotMerelyDelivery() throws Exception {
        TerminalOutputBuffer buffer = new TerminalOutputBuffer(2);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                buffer.append(new byte[]{1, 2}, 0, 2);
                AtomicReference<Thread> producer = new AtomicReference<>();
                Future<Boolean> appended = executor.submit(() -> {
                    producer.set(Thread.currentThread());
                    return buffer.append(new byte[]{3, 4}, 0, 2);
                });
                awaitWaiting(producer);
                assertOutput(buffer, 0, 2, new byte[]{1, 2});
                assertThrows(TimeoutException.class, () -> appended.get(25, TimeUnit.MILLISECONDS));
                assertOutput(buffer, 2, 2, new byte[]{3, 4});
                assertTrue(appended.get(3, TimeUnit.SECONDS));
            } finally {
                buffer.close();
            }
        }
    }

    @Test
    void shouldWakeBlockedProducerOnClose() throws Exception {
        TerminalOutputBuffer buffer = new TerminalOutputBuffer(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                buffer.append(new byte[]{1}, 0, 1);
                AtomicReference<Thread> producer = new AtomicReference<>();
                Future<Boolean> appended = executor.submit(() -> {
                    producer.set(Thread.currentThread());
                    return buffer.append(new byte[]{2}, 0, 1);
                });
                awaitWaiting(producer);
                buffer.close();
                assertFalse(appended.get(3, TimeUnit.SECONDS));
            } finally {
                buffer.close();
            }
        }
    }

    @Test
    void shouldRejectConcurrentReaderAndRecoverAfterInterruptedRead() throws Exception {
        TerminalOutputBuffer buffer = new TerminalOutputBuffer(4);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                AtomicReference<Thread> reader = new AtomicReference<>();
                Future<?> first = executor.submit(() -> {
                    reader.set(Thread.currentThread());
                    assertThrows(InterruptedException.class, () -> buffer.read(0, 4, Duration.ofSeconds(10)));
                });
                awaitWaiting(reader);
                assertEquals(SshTerminalManagement.ReadState.READ_BUSY, buffer.read(0, 4, WAIT));
                reader.get().interrupt();
                first.get(3, TimeUnit.SECONDS);
                buffer.append(new byte[]{1}, 0, 1);
                assertOutput(buffer, 0, 4, new byte[]{1});
            } finally {
                buffer.close();
            }
        }
    }

    @Test
    void shouldWakeWaitingReaderWhenDataArrives() throws Exception {
        TerminalOutputBuffer buffer = new TerminalOutputBuffer(4);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                AtomicReference<Thread> reader = new AtomicReference<>();
                Future<?> first = executor.submit(() -> {
                    reader.set(Thread.currentThread());
                    assertOutput(buffer, 0, 4, new byte[]{1, 2});
                    return null;
                });
                awaitWaiting(reader);
                buffer.append(new byte[]{1, 2}, 0, 2);
                first.get(3, TimeUnit.SECONDS);
            } finally {
                buffer.close();
            }
        }
    }

    private static void assertOutput(TerminalOutputBuffer buffer, long offset, int limit, byte[] expected)
        throws InterruptedException {
        try (SshTerminalManagement.Output output = assertInstanceOf(
            SshTerminalManagement.Output.class, buffer.read(offset, limit, WAIT))) {
            byte[] actual = new byte[output.data().size()];
            try {
                output.data().copyTo(actual, 0);
                assertArrayEquals(expected, actual);
                assertEquals(offset, output.offset());
                assertEquals(offset + expected.length, output.nextOffset());
            } finally {
                Arrays.fill(actual, (byte) 0);
            }
        }
    }

    /**
     * 确认任务已进入条件等待，不用固定长延迟假定并发顺序。
     */
    private static void awaitWaiting(AtomicReference<Thread> reference) throws InterruptedException {
        long started = System.nanoTime();
        while (System.nanoTime() - started < TimeUnit.SECONDS.toNanos(3)) {
            Thread thread = reference.get();
            if (thread != null && (thread.getState() == Thread.State.WAITING
                || thread.getState() == Thread.State.TIMED_WAITING)) {
                return;
            }
            Thread.sleep(1);
        }
        fail("Worker did not enter waiting state");
    }

    /**
     * 只在清零测试中观察私有数组，不扩大生产可见性。
     */
    private static byte[] storage(TerminalOutputBuffer buffer) throws ReflectiveOperationException {
        Field field = TerminalOutputBuffer.class.getDeclaredField("bytes");
        field.setAccessible(true);
        return (byte[]) field.get(buffer);
    }
}
