package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import org.apache.sshd.client.channel.ChannelShell;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 验证单 Shell 输入的并发拒绝、写入预算、故障因果链和副本清理。
 *
 * <p>使用 SDK 与流替身验证边界，不连接真实服务器或发送系统命令。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class TerminalInputWriterTest {
    private static final Duration WAIT = Duration.ofSeconds(3);

    @Test
    void shouldWriteWholeCopyFlushClearAndKeepCallerDataOpen() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        AtomicReference<byte[]> borrowed = new AtomicReference<>();
        doAnswer(invocation -> {
            byte[] bytes = invocation.getArgument(0);
            assertArrayEquals(new byte[]{1, 2, 3}, bytes);
            assertTrue(Thread.currentThread().isVirtual());
            borrowed.set(bytes);
            return null;
        }).when(sink).write(any(byte[].class));
        TerminalInputWriter writer = new TerminalInputWriter(channel, WAIT);
        try (SshTerminalData input = data()) {
            assertEquals(SshTerminalManagement.WriteResult.WRITTEN, writer.write(input, WAIT));
            assertEquals(3, input.size());
            assertArrayEquals(new byte[3], borrowed.get());
            verify(sink).flush();
        } finally {
            writer.close(WAIT);
        }
        writer.close(WAIT);
        verify(channel, never()).close(false);
        verify(sink, never()).close();
    }

    @Test
    void shouldRejectOverlappingInputWithoutSubmittingSecondBlock() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await();
            return null;
        }).when(sink).write(any(byte[].class));
        TerminalInputWriter writer = new TerminalInputWriter(channel, WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
             SshTerminalData first = data(); SshTerminalData second = data()) {
            try {
                Future<SshTerminalManagement.WriteResult> pending = executor.submit(() -> writer.write(first, WAIT));
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertEquals(SshTerminalManagement.WriteResult.INPUT_BUSY, writer.write(second, WAIT));
                verify(sink).write(any(byte[].class));
                release.countDown();
                assertEquals(SshTerminalManagement.WriteResult.WRITTEN, pending.get(3, TimeUnit.SECONDS));
                assertEquals(SshTerminalManagement.WriteResult.WRITTEN, writer.write(second, WAIT));
                verify(sink, times(2)).write(any(byte[].class));
            } finally {
                release.countDown();
                writer.close(WAIT);
            }
        }
    }

    @Test
    void shouldPreserveWriteFailureCloseShellAndRefuseReplay() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        IOException original = new IOException("Synthetic write failure");
        doThrow(original).when(sink).write(any(byte[].class));
        TerminalInputWriter writer = new TerminalInputWriter(channel, WAIT);
        try (SshTerminalData input = data()) {
            UncheckedIOException failure = assertThrows(UncheckedIOException.class, () -> writer.write(input, WAIT));
            assertSame(original, failure.getCause());
            assertEquals(SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE, writer.write(input, WAIT));
            verify(channel).close(false);
            verify(sink).write(any(byte[].class));
            verify(sink, never()).flush();
        } finally {
            writer.close(WAIT);
        }
    }

    @Test
    void shouldTreatFlushFailureAsUncertainSubmissionAndPreserveCause() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        IOException original = new IOException("Synthetic flush failure");
        doThrow(original).when(sink).flush();
        TerminalInputWriter writer = new TerminalInputWriter(channel, WAIT);
        try (SshTerminalData input = data()) {
            UncheckedIOException failure = assertThrows(UncheckedIOException.class, () -> writer.write(input, WAIT));
            assertSame(original, failure.getCause());
            verify(channel).close(false);
            assertEquals(SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE, writer.write(input, WAIT));
        } finally {
            writer.close(WAIT);
        }
    }

    @Test
    void shouldCloseOnTimeoutPreserveLateFailureAndClearOnlyAfterWorkerStops() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<byte[]> borrowed = new AtomicReference<>();
        IOException lateFailure = new IOException("Synthetic closed write");
        configureUninterruptibleWrite(sink, borrowed, entered, release, lateFailure);
        doAnswer(invocation -> {
            release.countDown();
            return null;
        }).when(channel).close(false);
        TerminalInputWriter writer = new TerminalInputWriter(channel, WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor(); SshTerminalData input = data()) {
            try {
                Future<UncheckedIOException> pending = executor.submit(() -> assertThrows(
                    UncheckedIOException.class, () -> writer.write(input, Duration.ofMillis(500))));
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                UncheckedIOException failure = pending.get(3, TimeUnit.SECONDS);
                assertInstanceOf(SocketTimeoutException.class, failure.getCause());
                assertArrayEquals(new Throwable[]{lateFailure}, failure.getCause().getSuppressed());
                assertArrayEquals(new byte[3], borrowed.get());
                assertEquals(3, input.size());
                verify(channel).close(false);
                verify(sink, never()).flush();
            } finally {
                release.countDown();
                writer.close(WAIT);
            }
        }
    }

    @Test
    void shouldPropagateCallerInterruptionAfterNecessaryCleanup() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<byte[]> borrowed = new AtomicReference<>();
        AtomicReference<Thread> caller = new AtomicReference<>();
        configureUninterruptibleWrite(sink, borrowed, entered, release, null);
        doAnswer(invocation -> {
            release.countDown();
            return null;
        }).when(channel).close(false);
        TerminalInputWriter writer = new TerminalInputWriter(channel, WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor(); SshTerminalData input = data()) {
            try {
                Future<?> pending = executor.submit(() -> {
                    caller.set(Thread.currentThread());
                    assertThrows(InterruptedException.class, () -> writer.write(input, WAIT));
                });
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                caller.get().interrupt();
                pending.get(3, TimeUnit.SECONDS);
                assertArrayEquals(new byte[3], borrowed.get());
                verify(channel).close(false);
            } finally {
                release.countDown();
                writer.close(WAIT);
            }
        }
    }

    @Test
    void shouldRejectInvalidArgumentsAndPreInterruptionBeforeWriting() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        assertThrows(NullPointerException.class, () -> new TerminalInputWriter(null, WAIT));
        assertThrows(NullPointerException.class, () -> new TerminalInputWriter(channel, null));
        assertThrows(IllegalArgumentException.class, () -> new TerminalInputWriter(channel, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new TerminalInputWriter(channel, Duration.ofSeconds(Long.MAX_VALUE)));
        TerminalInputWriter writer = new TerminalInputWriter(channel, WAIT);
        try (SshTerminalData input = data()) {
            assertThrows(NullPointerException.class, () -> writer.write(null, WAIT));
            assertThrows(NullPointerException.class, () -> writer.write(input, null));
            assertThrows(IllegalArgumentException.class, () -> writer.write(input, Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> writer.write(input, Duration.ofNanos(-1)));
            assertThrows(IllegalArgumentException.class, () -> writer.write(input, Duration.ofSeconds(Long.MAX_VALUE)));
            assertThrows(IllegalArgumentException.class, () -> writer.close(Duration.ZERO));
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedException.class, () -> writer.write(input, WAIT));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            input.close();
            assertThrows(IllegalStateException.class, () -> writer.write(input, WAIT));
            verifyNoInteractions(sink);
            verify(channel, never()).close(false);
        } finally {
            writer.close(WAIT);
        }
    }

    @Test
    void shouldRefuseUnavailableOrClosedWriterWithoutWritingOrClosingBorrowedStream() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        TerminalInputWriter writer = new TerminalInputWriter(channel, WAIT);
        try (SshTerminalData input = data()) {
            when(channel.isOpen()).thenReturn(false);
            assertEquals(SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE, writer.write(input, WAIT));
            when(channel.isOpen()).thenReturn(true);
            writer.close(WAIT);
            assertEquals(SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE, writer.write(input, WAIT));
            writer.close(WAIT);
            verifyNoInteractions(sink);
            verify(channel, never()).close(false);
        } finally {
            writer.close(WAIT);
        }
    }

    @Test
    void shouldRetainCleanupFailuresAndLiveCopyUntilLaterWorkerRelease() throws Exception {
        OutputStream sink = mock(OutputStream.class);
        ChannelShell channel = channel(sink);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<byte[]> borrowed = new AtomicReference<>();
        configureUninterruptibleWrite(sink, borrowed, entered, release, null);
        IllegalStateException closeFailure = new IllegalStateException("Synthetic Shell close failure");
        doThrow(closeFailure).when(channel).close(false);
        TerminalInputWriter writer = new TerminalInputWriter(channel, Duration.ofMillis(30));
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor(); SshTerminalData input = data()) {
            try {
                Future<UncheckedIOException> pending = executor.submit(() -> assertThrows(
                    UncheckedIOException.class, () -> writer.write(input, Duration.ofMillis(500))));
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                UncheckedIOException failure = pending.get(3, TimeUnit.SECONDS);
                assertInstanceOf(SocketTimeoutException.class, failure.getCause());
                assertSame(closeFailure, failure.getCause().getSuppressed()[0]);
                assertInstanceOf(IOException.class, failure.getCause().getSuppressed()[1]);
                assertArrayEquals(new byte[]{1, 2, 3}, borrowed.get());
                assertEquals(SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE, writer.write(input, WAIT));
            } finally {
                release.countDown();
                writer.close(WAIT);
            }
        }
        assertArrayEquals(new byte[3], borrowed.get());
    }

    private static ChannelShell channel(OutputStream sink) {
        ChannelShell channel = mock(ChannelShell.class);
        when(channel.isOpen()).thenReturn(true);
        when(channel.getInvertedIn()).thenReturn(sink);
        return channel;
    }

    private static SshTerminalData data() {
        return SshTerminalData.copyOf(new byte[]{1, 2, 3}, 0, 3);
    }

    /**
     * 通过闩锁显式保留写入任务，测试结束时必须释放并回收线程。
     */
    private static void configureUninterruptibleWrite(OutputStream sink, AtomicReference<byte[]> borrowed,
                                                      CountDownLatch entered, CountDownLatch release, IOException failure) throws IOException {
        doAnswer(invocation -> {
            borrowed.set(invocation.getArgument(0));
            entered.countDown();
            boolean interrupted = false;
            try {
                while (true) {
                    try {
                        release.await();
                        if (failure != null) throw failure;
                        return null;
                    } catch (InterruptedException cancellation) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }).when(sink).write(any(byte[].class));
    }
}
