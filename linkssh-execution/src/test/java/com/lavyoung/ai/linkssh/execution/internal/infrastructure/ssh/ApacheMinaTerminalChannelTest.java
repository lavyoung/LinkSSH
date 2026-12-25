package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.channel.ChannelPipedInputStream;
import org.apache.sshd.common.channel.LocalWindow;
import org.apache.sshd.common.future.CloseFuture;
import org.apache.sshd.common.future.DefaultCloseFuture;
import org.apache.sshd.common.future.SshFutureListener;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证终端通道组合、输出尾部、尺寸提交和关闭期间的资源及输入边界。
 *
 * <p>组合实际 MINA 本地管道与 SDK 替身，不连接个人服务器或执行系统命令。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class ApacheMinaTerminalChannelTest {
    private static final Duration WAIT = Duration.ofSeconds(3);

    @Test
    void shouldAutomaticallyReleaseFullOutputBufferWhenParentCloses() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 4, WAIT);
        DefaultCloseFuture parentClosed = new DefaultCloseFuture("synthetic-full-buffer-parent", null);
        ClientSession parent = parentWithCloseFuture(parentClosed);
        terminal.watchParent(parent, WAIT);
        try {
            source.receive(new byte[]{1, 2, 3, 4, 5}, 0, 5);
            try (SshTerminalManagement.Output output = assertInstanceOf(SshTerminalManagement.Output.class,
                terminal.read(0, 4, WAIT))) {
                assertEquals(4, output.data().size());
            }
            parentClosed.setClosed();
            long started = System.nanoTime();
            while (source.isOpen()) {
                if (System.nanoTime() - started >= WAIT.toNanos()) {
                    fail("Parent close did not release the terminal output source");
                }
                Thread.sleep(1);
            }
            assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, terminal.read(0, 4, WAIT));
            assertThrows(IllegalStateException.class, () -> terminal.watchParent(parent, WAIT));
        } finally {
            terminal.close(WAIT);
        }
        verify(parent).removeCloseFutureListener(any());
        verify(parent, never()).close(anyBoolean());
    }

    @Test
    void shouldJoinParentCleanupOutsideResourceLockWhenForegroundCloseIsAlreadyRunning() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        CloseFuture closed = mock(CloseFuture.class);
        when(closed.isClosed()).thenReturn(true);
        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            closing.countDown();
            release.await();
            return closed;
        }).when(shell).close(false);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        DefaultCloseFuture parentClosed = new DefaultCloseFuture("synthetic-close-race-parent", null);
        ClientSession parent = parentWithCloseFuture(parentClosed);
        terminal.watchParent(parent, WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> foreground = executor.submit(() -> {
                terminal.close(WAIT);
                return null;
            });
            try {
                assertTrue(closing.await(3, TimeUnit.SECONDS));
                parentClosed.setClosed();
                release.countDown();
                foreground.get(3, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        assertFalse(source.isOpen());
        verify(shell, times(2)).close(false);
        verify(parent).removeCloseFutureListener(any());
        verify(parent, never()).close(anyBoolean());
    }

    @Test
    void shouldReportBackgroundCleanupFailureToForegroundOwnerWithoutWaitingForItself() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        CloseFuture closed = mock(CloseFuture.class);
        when(closed.isClosed()).thenReturn(true);
        IllegalStateException original = new IllegalStateException("Synthetic background cleanup failure");
        CountDownLatch attempted = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                attempted.countDown();
                throw original;
            }
            return closed;
        }).when(shell).close(false);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        DefaultCloseFuture parentClosed = new DefaultCloseFuture("synthetic-failed-parent", null);
        ClientSession parent = parentWithCloseFuture(parentClosed);
        terminal.watchParent(parent, WAIT);
        parentClosed.setClosed();
        assertTrue(attempted.await(3, TimeUnit.SECONDS));
        assertSame(original, assertThrows(IllegalStateException.class, () -> terminal.close(WAIT)));
        assertFalse(source.isOpen());
        verify(parent).removeCloseFutureListener(any());
        verify(parent, never()).close(anyBoolean());
    }

    private static ClientSession parentWithCloseFuture(DefaultCloseFuture closed) {
        ClientSession parent = mock(ClientSession.class);
        doAnswer(invocation -> {
            SshFutureListener<CloseFuture> listener = invocation.getArgument(0);
            closed.addListener(listener);
            return null;
        }).when(parent).addCloseFutureListener(any());
        doAnswer(invocation -> {
            SshFutureListener<CloseFuture> listener = invocation.getArgument(0);
            closed.removeListener(listener);
            return null;
        }).when(parent).removeCloseFutureListener(any());
        return parent;
    }

    @Test
    void shouldCombineInputOutputResizeAndRepeatedCloseWithoutClosingParent() throws Exception {
        ChannelPipedInputStream source = pipe();
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        ChannelShell shell = shell(source, sink);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try {
            try (SshTerminalData input = data()) {
                assertEquals(SshTerminalManagement.WriteResult.WRITTEN, terminal.write(input, WAIT));
                assertEquals(2, input.size());
            }
            assertArrayEquals(new byte[]{1, 2}, sink.toByteArray());
            source.receive(new byte[]{3, 4}, 0, 2);
            assertOutput(terminal, new byte[]{3, 4});
            assertEquals(SshTerminalManagement.ResizeResult.RESIZED,
                terminal.resize(new SshTerminalSize(120, 40), WAIT));
            verify(shell).sendWindowChange(120, 40, 0, 0);
        } finally {
            terminal.close(WAIT);
            sink.reset();
        }
        terminal.close(WAIT);
        assertFalse(source.isOpen());
        assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, terminal.read(0, 8, WAIT));
        assertEquals(SshTerminalManagement.ResizeResult.TERMINAL_NOT_AVAILABLE,
            terminal.resize(new SshTerminalSize(80, 24), WAIT));
        verify(shell, never()).getClientSession();
    }

    @Test
    void shouldDeliverTailAfterShellEndsUntilAcknowledged() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try {
            source.receive(new byte[]{5, 6}, 0, 2);
            source.eof();
            when(shell.isOpen()).thenReturn(false);
            assertOutput(terminal, new byte[]{5, 6});
            assertOutput(terminal, new byte[]{5, 6});
            assertEquals(SshTerminalManagement.ReadState.END_OF_STREAM, terminal.read(2, 8, WAIT));
        } finally {
            terminal.close(WAIT);
        }
    }

    @Test
    void shouldContinueClosingInputAndOutputAfterShellCloseFails() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        IllegalStateException original = new IllegalStateException("Synthetic Shell close failure");
        doThrow(original).when(shell).close(false);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        assertSame(original, assertThrows(IllegalStateException.class, () -> terminal.close(WAIT)));
        assertFalse(source.isOpen());
        try (SshTerminalData input = data()) {
            assertEquals(SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE, terminal.write(input, WAIT));
        }
        assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, terminal.read(0, 8, WAIT));
    }

    @Test
    void shouldTimeoutCompetingCloseWithoutEnteringAnotherCleanupFlow() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        CloseFuture closed = mock(CloseFuture.class);
        when(closed.isClosed()).thenReturn(true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await();
            return closed;
        }).when(shell).close(false);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> first = executor.submit(() -> {
                terminal.close(WAIT);
                return null;
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                Future<?> second = executor.submit(() -> {
                    terminal.close(Duration.ofMillis(30));
                    return null;
                });
                ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> second.get(1, TimeUnit.SECONDS));
                UncheckedIOException timeout = assertInstanceOf(UncheckedIOException.class, failure.getCause());
                assertInstanceOf(java.net.SocketTimeoutException.class, timeout.getCause());
                verify(shell, times(1)).close(false);
                verify(shell, never()).close(true);
                assertTrue(source.isOpen(), "Competing cleanup must not release the first cleanup's resources");
            } finally {
                release.countDown();
                first.get(3, TimeUnit.SECONDS);
            }
        }
        assertFalse(source.isOpen());
        terminal.close(WAIT);
    }

    @Test
    void shouldFinishSerializedCleanupAndRestoreInterruptionReceivedWhileWaitingForLock() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        CloseFuture closed = mock(CloseFuture.class);
        when(closed.isClosed()).thenReturn(true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<Thread> waiting = new AtomicReference<>();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                entered.countDown();
                release.await();
            }
            return closed;
        }).when(shell).close(false);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> first = executor.submit(() -> {
                terminal.close(WAIT);
                return null;
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                Future<Boolean> second = executor.submit(() -> {
                    waiting.set(Thread.currentThread());
                    assertThrows(InterruptedException.class, () -> terminal.close(WAIT));
                    return Thread.currentThread().isInterrupted();
                });
                long started = System.nanoTime();
                while (waiting.get() == null || waiting.get().getState() != Thread.State.TIMED_WAITING) {
                    if (System.nanoTime() - started >= WAIT.toNanos()) {
                        fail("Competing close did not enter timed lock waiting");
                    }
                    Thread.sleep(1);
                }
                assertEquals(1, attempts.get());
                waiting.get().interrupt();
                release.countDown();
                first.get(3, TimeUnit.SECONDS);
                assertTrue(second.get(3, TimeUnit.SECONDS));
                assertEquals(2, attempts.get());
                assertFalse(source.isOpen());
            } finally {
                release.countDown();
            }
        }
        terminal.close(WAIT);
    }

    @Test
    void shouldPerformCleanupAndRestorePreexistingInterruption() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> terminal.close(WAIT));
            assertTrue(Thread.currentThread().isInterrupted());
            assertFalse(source.isOpen());
            verify(shell).close(false);
        } finally {
            Thread.interrupted();
            terminal.close(WAIT);
        }
    }

    @Test
    void shouldSerializeSizeRequestsAndRejectExpiredWaitWithoutSubmittingIt() throws Exception {
        ChannelShell shell = shell(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await();
            return null;
        }).when(shell).sendWindowChange(100, 30, 0, 0);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> resizing = executor.submit(() -> terminal.resize(new SshTerminalSize(100, 30), WAIT));
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(UncheckedIOException.class,
                    () -> terminal.resize(new SshTerminalSize(110, 35), Duration.ofMillis(30)));
                verify(shell, never()).sendWindowChange(110, 35, 0, 0);
                release.countDown();
                resizing.get(3, TimeUnit.SECONDS);
            } finally {
                release.countDown();
                terminal.close(WAIT);
            }
        }
    }

    @Test
    void shouldPreserveSizeSubmissionFailure() throws Exception {
        ChannelShell shell = shell(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream());
        IOException original = new IOException("Synthetic resize failure");
        doThrow(original).when(shell).sendWindowChange(100, 30, 0, 0);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try {
            UncheckedIOException failure = assertThrows(UncheckedIOException.class,
                () -> terminal.resize(new SshTerminalSize(100, 30), WAIT));
            assertSame(original, failure.getCause());
        } finally {
            terminal.close(WAIT);
        }
    }

    @Test
    void shouldReportUnfinishedShellCloseAndAllowAnotherCleanupAttempt() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        CloseFuture pending = mock(CloseFuture.class);
        doReturn(pending).when(shell).close(false);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try {
            UncheckedIOException failure = assertThrows(UncheckedIOException.class, () -> terminal.close(WAIT));
            assertInstanceOf(IOException.class, failure.getCause());
            assertFalse(source.isOpen());
            verify(shell).close(true);
        } finally {
            when(pending.isClosed()).thenReturn(true);
            terminal.close(WAIT);
        }
    }

    @Test
    void shouldLeaveUnacceptedShellToCallerAndRejectInvalidOperationBudgets() throws Exception {
        ChannelPipedInputStream source = pipe();
        ChannelShell shell = shell(source, new ByteArrayOutputStream());
        assertThrows(NullPointerException.class, () -> new ApacheMinaTerminalChannel(null, 8, WAIT));
        assertThrows(IllegalArgumentException.class, () -> new ApacheMinaTerminalChannel(shell, 0, WAIT));
        assertTrue(source.isOpen());
        verify(shell, never()).close(false);
        when(shell.isOpen()).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> new ApacheMinaTerminalChannel(shell, 8, WAIT));
        when(shell.isOpen()).thenReturn(true);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try {
            assertThrows(NullPointerException.class, () -> terminal.resize(null, WAIT));
            assertThrows(IllegalArgumentException.class,
                () -> terminal.resize(new SshTerminalSize(80, 24), Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> terminal.close(Duration.ZERO));
            assertTrue(source.isOpen());
        } finally {
            terminal.close(WAIT);
        }
    }

    @Test
    void shouldRejectNewInputAsSoonAsCloseBeginsEvenBeforeSdkCloseCompletes() throws Exception {
        ChannelPipedInputStream source = pipe();
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        ChannelShell shell = shell(source, sink);
        CloseFuture closed = mock(CloseFuture.class);
        when(closed.isClosed()).thenReturn(true);
        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            closing.countDown();
            release.await();
            when(shell.isOpen()).thenReturn(false);
            return closed;
        }).when(shell).close(false);
        ApacheMinaTerminalChannel terminal = new ApacheMinaTerminalChannel(shell, 8, WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor(); SshTerminalData input = data()) {
            Future<?> close = executor.submit(() -> {
                terminal.close(WAIT);
                return null;
            });
            try {
                assertTrue(closing.await(3, TimeUnit.SECONDS));
                assertEquals(SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE, terminal.write(input, WAIT));
                assertEquals(0, sink.size());
                assertThrows(NullPointerException.class, () -> terminal.write(null, WAIT));
                assertThrows(IllegalArgumentException.class, () -> terminal.write(input, Duration.ZERO));
                try (SshTerminalData closedInput = data()) {
                    closedInput.close();
                    assertThrows(IllegalStateException.class, () -> terminal.write(closedInput, WAIT));
                }
            } finally {
                release.countDown();
                close.get(3, TimeUnit.SECONDS);
                sink.reset();
            }
        }
        assertFalse(source.isOpen());
    }

    private static ChannelShell shell(InputStream source, OutputStream sink) {
        ChannelShell shell = mock(ChannelShell.class);
        when(shell.isOpen()).thenReturn(true);
        when(shell.getInvertedIn()).thenReturn(sink);
        when(shell.getInvertedOut()).thenReturn(source);
        CloseFuture closed = mock(CloseFuture.class);
        when(closed.isClosed()).thenReturn(true);
        when(shell.close(false)).thenAnswer(invocation -> {
            when(shell.isOpen()).thenReturn(false);
            return closed;
        });
        return shell;
    }

    private static ChannelPipedInputStream pipe() {
        LocalWindow window = mock(LocalWindow.class);
        when(window.isOpen()).thenReturn(true);
        return new ChannelPipedInputStream(window, 0L);
    }

    private static SshTerminalData data() {
        return SshTerminalData.copyOf(new byte[]{1, 2}, 0, 2);
    }

    private static void assertOutput(ApacheMinaTerminalChannel terminal, byte[] expected) throws Exception {
        try (SshTerminalManagement.Output output = assertInstanceOf(
            SshTerminalManagement.Output.class, terminal.read(0, 8, WAIT))) {
            byte[] actual = new byte[output.data().size()];
            try {
                output.data().copyTo(actual, 0);
                assertArrayEquals(expected, actual);
            } finally {
                Arrays.fill(actual, (byte) 0);
            }
        }
    }
}
