package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import org.apache.sshd.common.channel.ChannelPipedInputStream;
import org.apache.sshd.common.channel.LocalWindow;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 验证终端输出资源所有权、实际 MINA 管道关闭及线程等待预算。
 *
 * <p>只使用合成字节、本地管道和受控流，不连接个人服务器。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class TerminalOutputSessionTest {
    private static final Duration WAIT = Duration.ofSeconds(3);

    @Test
    void shouldRejectInvalidConstructionAndCloseBudgetsWithoutClosingSource() throws Exception {
        assertThrows(NullPointerException.class, () -> new TerminalOutputSession(null, 1));
        ChannelPipedInputStream source = pipe();
        assertThrows(IllegalArgumentException.class, () -> new TerminalOutputSession(source, 0));
        assertTrue(source.isOpen());
        TerminalOutputSession session = new TerminalOutputSession(source, 4);
        try {
            assertThrows(NullPointerException.class, () -> session.close(null));
            assertThrows(IllegalArgumentException.class, () -> session.close(Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> session.close(Duration.ofNanos(-1)));
            assertThrows(IllegalArgumentException.class, () -> session.close(Duration.ofSeconds(Long.MAX_VALUE)));
            assertTrue(source.isOpen());
        } finally {
            session.close(WAIT);
        }
    }

    @Test
    void shouldPreserveNormalTailUntilAcknowledgedAndAllowRepeatedClose() throws Exception {
        ChannelPipedInputStream source = pipe();
        TerminalOutputSession session = new TerminalOutputSession(source, 4);
        Thread reader = reader(session);
        try {
            assertTrue(reader.isVirtual());
            source.receive(new byte[]{1, 2, 3}, 0, 3);
            source.eof();
            assertOutput(session, new byte[]{1, 2, 3});
            assertOutput(session, new byte[]{1, 2, 3});
            assertEquals(SshTerminalManagement.ReadState.END_OF_STREAM, session.read(3, 4, WAIT));
        } finally {
            session.close(WAIT);
        }
        session.close(WAIT);
        assertFalse(reader.isAlive());
        assertFalse(source.isOpen());
        assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, session.read(0, 4, WAIT));
    }

    @Test
    void shouldWakeActualMinaReadAndStopReaderOnClose() throws Exception {
        ChannelPipedInputStream source = pipe();
        TerminalOutputSession session = new TerminalOutputSession(source, 4);
        Thread reader = reader(session);
        try {
            awaitWaiting(reader);
        } finally {
            session.close(WAIT);
        }
        assertFalse(source.isOpen());
        assertFalse(reader.isAlive());
    }

    @Test
    void shouldReleaseFullBufferAndStopReaderOnClose() throws Exception {
        ChannelPipedInputStream source = pipe();
        TerminalOutputSession session = new TerminalOutputSession(source, 1);
        Thread reader = reader(session);
        try {
            source.receive(new byte[]{1, 2}, 0, 2);
            assertOutput(session, new byte[]{1});
            awaitWaiting(reader);
        } finally {
            session.close(WAIT);
        }
        assertFalse(reader.isAlive());
        assertFalse(source.isOpen());
    }

    @Test
    void shouldPreserveReadFailureThroughSessionBoundary() throws Exception {
        InputStream source = mock(InputStream.class);
        IOException original = new IOException("Synthetic output failure");
        when(source.read(any(byte[].class))).thenThrow(original);
        TerminalOutputSession session = new TerminalOutputSession(source, 4);
        try {
            UncheckedIOException failure = assertThrows(UncheckedIOException.class, () -> session.read(0, 4, WAIT));
            assertSame(original, failure.getCause());
        } finally {
            session.close(WAIT);
        }
        assertFalse(reader(session).isAlive());
        verify(source).close();
    }

    @Test
    void shouldStopReaderEvenWhenSourceCloseFailsAndPreserveOriginalFailure() throws Exception {
        InputStream source = mock(InputStream.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        configureBlockedRead(source, entered, release);
        IOException original = new IOException("Synthetic close failure");
        doAnswer(invocation -> {
            release.countDown();
            throw original;
        }).when(source).close();
        TerminalOutputSession session = new TerminalOutputSession(source, 4);
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertSame(original, assertThrows(IOException.class, () -> session.close(WAIT)));
            assertFalse(reader(session).isAlive());
            assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, session.read(0, 4, WAIT));
        } finally {
            release.countDown();
            assertTrue(reader(session).join(WAIT));
        }
    }

    @Test
    void shouldUseRemainingBudgetInsteadOfElapsedTimeWhenWaitingForReader() throws Exception {
        InputStream source = mock(InputStream.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch closing = new CountDownLatch(1);
        configureBlockedRead(source, entered, release);
        doAnswer(invocation -> {
            closing.countDown();
            return null;
        }).when(source).close();
        TerminalOutputSession session = new TerminalOutputSession(source, 4);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                Future<?> close = executor.submit(() -> {
                    session.close(WAIT);
                    return null;
                });
                assertTrue(closing.await(3, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> close.get(100, TimeUnit.MILLISECONDS));
                release.countDown();
                close.get(3, TimeUnit.SECONDS);
                assertFalse(reader(session).isAlive());
            } finally {
                release.countDown();
            }
        } finally {
            session.close(WAIT);
        }
    }

    @Test
    void shouldReportTimeoutWithoutPretendingReaderStoppedAndAllowLaterCleanup() throws Exception {
        InputStream source = mock(InputStream.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        configureBlockedRead(source, entered, release);
        TerminalOutputSession session = new TerminalOutputSession(source, 4);
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertThrows(IOException.class, () -> session.close(Duration.ofMillis(30)));
            assertTrue(reader(session).isAlive());
            assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, session.read(0, 4, WAIT));
        } finally {
            release.countDown();
            session.close(WAIT);
        }
        assertFalse(reader(session).isAlive());
    }

    private static ChannelPipedInputStream pipe() {
        LocalWindow window = mock(LocalWindow.class);
        when(window.isOpen()).thenReturn(true);
        return new ChannelPipedInputStream(window, 0L);
    }

    private static Thread reader(TerminalOutputSession session) throws ReflectiveOperationException {
        Field field = TerminalOutputSession.class.getDeclaredField("reader");
        field.setAccessible(true);
        return (Thread) field.get(session);
    }

    private static void assertOutput(TerminalOutputSession session, byte[] expected) throws InterruptedException {
        try (SshTerminalManagement.Output block = assertInstanceOf(
            SshTerminalManagement.Output.class, session.read(0, 4, WAIT))) {
            byte[] actual = new byte[block.data().size()];
            try {
                block.data().copyTo(actual, 0);
                assertArrayEquals(expected, actual);
            } finally {
                Arrays.fill(actual, (byte) 0);
            }
        }
    }

    private static void awaitWaiting(Thread reader) throws InterruptedException {
        long started = System.nanoTime();
        while (System.nanoTime() - started < WAIT.toNanos()) {
            if (reader.getState() == Thread.State.WAITING) return;
            Thread.sleep(1);
        }
        fail("Terminal output reader did not enter waiting");
    }

    private static void configureBlockedRead(InputStream source, CountDownLatch entered, CountDownLatch release)
        throws IOException {
        when(source.read(any(byte[].class))).thenAnswer(invocation -> {
            entered.countDown();
            boolean interrupted = false;
            try {
                while (true) {
                    try {
                        release.await();
                        return -1;
                    } catch (InterruptedException cancellation) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        });
    }
}
