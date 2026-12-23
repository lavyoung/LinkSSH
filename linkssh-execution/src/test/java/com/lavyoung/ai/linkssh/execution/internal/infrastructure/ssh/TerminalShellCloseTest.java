package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.common.future.CloseFuture;
import org.apache.sshd.common.future.DefaultCloseFuture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证协议关闭优先、超时强制补偿、诊断因果链及中断保留契约。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class TerminalShellCloseTest {
    @Test
    void shouldBeginProtocolCloseWithoutForcingOrWaiting() {
        ChannelShell shell = mock(ChannelShell.class);
        CloseFuture pending = mock(CloseFuture.class);
        when(shell.close(false)).thenReturn(pending);
        assertSame(pending, TerminalShellClose.begin(shell));
        verify(shell).close(false);
        verify(shell, never()).close(true);
        verifyNoInteractions(pending);
    }

    @Test
    void shouldPreserveBeginFailureAndFailedForceCompensation() {
        ChannelShell shell = mock(ChannelShell.class);
        IllegalStateException original = new IllegalStateException("Synthetic protocol close failure");
        IllegalArgumentException cleanup = new IllegalArgumentException("Synthetic force close failure");
        doThrow(original).when(shell).close(false);
        doThrow(cleanup).when(shell).close(true);
        assertSame(original, assertThrows(IllegalStateException.class, () -> TerminalShellClose.begin(shell)));
        assertArrayEquals(new Throwable[]{cleanup}, original.getSuppressed());
    }

    @Test
    void shouldAcceptAlreadyClosedFutureEvenWhenWaitBudgetIsExhausted() throws Exception {
        ChannelShell shell = mock(ChannelShell.class);
        CloseFuture pending = mock(CloseFuture.class);
        when(pending.isClosed()).thenReturn(true);
        TerminalShellClose.awaitOrForce(shell, pending, 0);
        verifyNoInteractions(shell);
        verify(pending).isClosed();
        verifyNoMoreInteractions(pending);
    }

    @Test
    void shouldAwaitProtocolCloseWithinRemainingBudgetWithoutForcing() throws Exception {
        ChannelShell shell = mock(ChannelShell.class);
        CloseFuture pending = mock(CloseFuture.class);
        long remaining = Duration.ofSeconds(1).toNanos();
        when(pending.isClosed()).thenReturn(false, true);
        when(pending.awaitUninterruptibly(remaining, TimeUnit.NANOSECONDS)).thenReturn(true);
        TerminalShellClose.awaitOrForce(shell, pending, remaining);
        verify(pending).awaitUninterruptibly(remaining, TimeUnit.NANOSECONDS);
        verifyNoInteractions(shell);
    }

    @Test
    void shouldForceOnExpiredBudgetAndKeepForceFailureAsSuppressed() {
        ChannelShell shell = mock(ChannelShell.class);
        CloseFuture pending = mock(CloseFuture.class);
        IllegalStateException cleanup = new IllegalStateException("Synthetic force close failure");
        doThrow(cleanup).when(shell).close(true);
        IOException failure = assertThrows(IOException.class,
            () -> TerminalShellClose.awaitOrForce(shell, pending, -1));
        assertArrayEquals(new Throwable[]{cleanup}, failure.getSuppressed());
        verify(shell).close(true);
        verify(pending).isClosed();
        verifyNoMoreInteractions(pending);
    }

    @Test
    void shouldForceAfterWaitExpiresWithoutReportingProtocolSuccess() {
        ChannelShell shell = mock(ChannelShell.class);
        CloseFuture pending = mock(CloseFuture.class);
        long remaining = Duration.ofMillis(10).toNanos();
        assertThrows(IOException.class, () -> TerminalShellClose.awaitOrForce(shell, pending, remaining));
        verify(pending).awaitUninterruptibly(remaining, TimeUnit.NANOSECONDS);
        verify(shell).close(true);
    }

    @Test
    void shouldPreserveSdkWaitFailureWhileAttemptingForceCleanup() {
        ChannelShell shell = mock(ChannelShell.class);
        CloseFuture pending = mock(CloseFuture.class);
        IllegalStateException original = new IllegalStateException("Synthetic close wait failure");
        when(pending.isClosed()).thenThrow(original);
        assertSame(original, assertThrows(IllegalStateException.class,
            () -> TerminalShellClose.awaitOrForce(shell, pending, 1)));
        verify(shell).close(true);
    }

    @Test
    void shouldLeaveMissingFutureToPreviouslyHandledBeginFailure() throws Exception {
        ChannelShell shell = mock(ChannelShell.class);
        TerminalShellClose.awaitOrForce(shell, null, 1);
        verifyNoInteractions(shell);
    }

    @Test
    void shouldPreserveInterruptionWhileWaitingForActualMinaCloseFuture() throws Exception {
        ChannelShell shell = mock(ChannelShell.class);
        DefaultCloseFuture pending = new DefaultCloseFuture("synthetic-terminal-close", null);
        CountDownLatch entered = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> task = executor.submit(() -> {
                worker.set(Thread.currentThread());
                entered.countDown();
                TerminalShellClose.awaitOrForce(shell, pending, Duration.ofSeconds(3).toNanos());
                return Thread.currentThread().isInterrupted();
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                long started = System.nanoTime();
                while (worker.get().getState() != Thread.State.TIMED_WAITING) {
                    if (System.nanoTime() - started >= Duration.ofSeconds(3).toNanos()) {
                        fail("Close worker did not enter the SDK wait");
                    }
                    Thread.sleep(1);
                }
                worker.get().interrupt();
                pending.setClosed();
                assertTrue(task.get(3, TimeUnit.SECONDS));
                verifyNoInteractions(shell);
            } finally {
                pending.setClosed();
            }
        }
    }
}
