package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 验证输出搬运的字节范围、结束语义、背压取消与借用资源边界。
 *
 * <p>仅使用合成字节和流替身，不连接服务器或读取终端数据。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class TerminalOutputPumpTest {
    private static final Duration WAIT = Duration.ofSeconds(3);

    @Test
    void shouldRejectMissingBorrowedResources() {
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            assertThrows(NullPointerException.class, () -> new TerminalOutputPump(null, buffer));
            assertThrows(NullPointerException.class, () -> new TerminalOutputPump(mock(InputStream.class), null));
        }
    }

    @Test
    void shouldTransferOnlyValidBytesClearTemporaryStorageAndPreserveTailUntilAcknowledged() throws Exception {
        InputStream source = mock(InputStream.class);
        AtomicReference<byte[]> borrowedBatch = new AtomicReference<>();
        AtomicInteger reads = new AtomicInteger();
        when(source.read(any(byte[].class))).thenAnswer(invocation -> {
            byte[] batch = invocation.getArgument(0);
            borrowedBatch.set(batch);
            if (reads.getAndIncrement() == 0) {
                Arrays.fill(batch, (byte) 9);
                batch[0] = 1;
                batch[1] = 2;
                return 2;
            }
            assertArrayEquals(new byte[batch.length], batch);
            return -1;
        });
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            TerminalOutputPump pump = new TerminalOutputPump(source, buffer);
            pump.run();
            assertOutput(buffer, new byte[]{1, 2});
            assertOutput(buffer, new byte[]{1, 2});
            assertEquals(SshTerminalManagement.ReadState.END_OF_STREAM, buffer.read(2, 4, WAIT));
            assertArrayEquals(new byte[borrowedBatch.get().length], borrowedBatch.get());
            assertThrows(IllegalStateException.class, pump::run);
            verify(source, never()).close();
        }
    }

    @Test
    void shouldRetainIoCauseAndClearEvenPartiallyFilledReadBuffer() throws Exception {
        InputStream source = mock(InputStream.class);
        AtomicReference<byte[]> borrowedBatch = new AtomicReference<>();
        IOException failure = new IOException("Synthetic read failure");
        when(source.read(any(byte[].class))).thenAnswer(invocation -> {
            byte[] batch = invocation.getArgument(0);
            borrowedBatch.set(batch);
            Arrays.fill(batch, (byte) 1);
            throw failure;
        });
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            new TerminalOutputPump(source, buffer).run();
            UncheckedIOException result = assertThrows(UncheckedIOException.class, () -> buffer.read(0, 4, WAIT));
            assertSame(failure, result.getCause());
            assertArrayEquals(new byte[borrowedBatch.get().length], borrowedBatch.get());
            verify(source, never()).close();
        }
    }

    @Test
    void shouldPreserveRuntimeFailureWithoutReportingNormalEof() throws Exception {
        InputStream source = mock(InputStream.class);
        IllegalStateException failure = new IllegalStateException("Synthetic stream failure");
        when(source.read(any(byte[].class))).thenThrow(failure);
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            new TerminalOutputPump(source, buffer).run();
            assertSame(failure, assertThrows(IllegalStateException.class, () -> buffer.read(0, 4, WAIT)));
        }
    }

    @Test
    void shouldRejectZeroProgressInsteadOfSpinning() throws Exception {
        InputStream source = mock(InputStream.class);
        when(source.read(any(byte[].class))).thenReturn(0);
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            new TerminalOutputPump(source, buffer).run();
            assertThrows(UncheckedIOException.class, () -> buffer.read(0, 4, WAIT));
            verify(source).read(any(byte[].class));
        }
    }

    @Test
    void shouldPreservePreexistingInterruptionAndAvoidReadingSource() throws Exception {
        InputStream source = mock(InputStream.class);
        try (TerminalOutputBuffer buffer = new TerminalOutputBuffer(4)) {
            Thread.currentThread().interrupt();
            try {
                new TerminalOutputPump(source, buffer).run();
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            IllegalStateException failure = assertThrows(IllegalStateException.class, () -> buffer.read(0, 4, WAIT));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            verifyNoInteractions(source);
        }
    }

    @Test
    void shouldStopReadingMoreSourceWhileBackpressuredAndPreserveInterruption() throws Exception {
        InputStream source = mock(InputStream.class);
        AtomicReference<byte[]> batch = new AtomicReference<>();
        configureTwoByteRead(source, batch);
        TerminalOutputBuffer buffer = new TerminalOutputBuffer(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicBoolean interruptRestored = new AtomicBoolean();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> task = executor.submit(() -> {
                    worker.set(Thread.currentThread());
                    new TerminalOutputPump(source, buffer).run();
                    interruptRestored.set(Thread.currentThread().isInterrupted());
                });
                awaitBackpressure(worker);
                verify(source).read(any(byte[].class));
                worker.get().interrupt();
                task.get(3, TimeUnit.SECONDS);
                assertTrue(interruptRestored.get());
                IllegalStateException failure = assertThrows(IllegalStateException.class, () -> buffer.read(0, 1, WAIT));
                assertInstanceOf(InterruptedException.class, failure.getCause());
                assertArrayEquals(new byte[batch.get().length], batch.get());
                verify(source, never()).close();
            } finally {
                buffer.close();
                if (worker.get() != null) worker.get().interrupt();
            }
        }
    }

    @Test
    void shouldExitBackpressureWhenOwnerClosesBufferWithoutClosingBorrowedStream() throws Exception {
        InputStream source = mock(InputStream.class);
        AtomicReference<byte[]> batch = new AtomicReference<>();
        configureTwoByteRead(source, batch);
        TerminalOutputBuffer buffer = new TerminalOutputBuffer(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> task = executor.submit(() -> {
                    worker.set(Thread.currentThread());
                    new TerminalOutputPump(source, buffer).run();
                });
                awaitBackpressure(worker);
                buffer.close();
                task.get(3, TimeUnit.SECONDS);
                assertArrayEquals(new byte[batch.get().length], batch.get());
                assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, buffer.read(0, 1, WAIT));
                verify(source).read(any(byte[].class));
                verify(source, never()).close();
            } finally {
                buffer.close();
                if (worker.get() != null) worker.get().interrupt();
            }
        }
    }

    private static void configureTwoByteRead(InputStream source, AtomicReference<byte[]> reference) throws IOException {
        when(source.read(any(byte[].class))).thenAnswer(invocation -> {
            byte[] batch = invocation.getArgument(0);
            reference.set(batch);
            batch[0] = 1;
            batch[1] = 2;
            return 2;
        });
    }

    private static void assertOutput(TerminalOutputBuffer buffer, byte[] expected) throws InterruptedException {
        try (SshTerminalManagement.Output output = assertInstanceOf(
            SshTerminalManagement.Output.class, buffer.read(0, 4, WAIT))) {
            byte[] actual = new byte[output.data().size()];
            try {
                output.data().copyTo(actual, 0);
                assertArrayEquals(expected, actual);
            } finally {
                Arrays.fill(actual, (byte) 0);
            }
        }
    }

    private static void awaitBackpressure(AtomicReference<Thread> worker) throws InterruptedException {
        long started = System.nanoTime();
        while (System.nanoTime() - started < TimeUnit.SECONDS.toNanos(3)) {
            Thread thread = worker.get();
            if (thread != null && thread.getState() == Thread.State.WAITING) return;
            Thread.sleep(1);
        }
        fail("Output pump did not enter backpressure waiting");
    }
}
