package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.future.CloseFuture;
import org.apache.sshd.common.future.DefaultCloseFuture;
import org.apache.sshd.common.future.SshFutureListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证真实 SDK 关闭 Future 驱动的异步清理、任务结果与解绑竞争。
 *
 * <p>不读取凭据或连接外部主机；阻塞夹具均由 finally 释放。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(10)
class TerminalParentCloseWatcherTest {
    private static final Duration WAIT = Duration.ofSeconds(3);
    private final ClientSession parent = mock(ClientSession.class);
    private final SshTerminalPort.Channel terminal = mock(SshTerminalPort.Channel.class);
    private final DefaultCloseFuture closed = new DefaultCloseFuture("synthetic-parent", null);
    private final AtomicReference<SshFutureListener<CloseFuture>> registered = new AtomicReference<>();

    @BeforeEach
    void connectRealCloseFutureToSessionFixture() {
        doAnswer(invocation -> {
            SshFutureListener<CloseFuture> listener = invocation.getArgument(0);
            registered.set(listener);
            closed.addListener(listener);
            return null;
        }).when(parent).addCloseFutureListener(any());
        doAnswer(invocation -> {
            SshFutureListener<CloseFuture> listener = invocation.getArgument(0);
            closed.removeListener(listener);
            return null;
        }).when(parent).removeCloseFutureListener(any());
    }

    @Test
    void shouldValidateDependenciesAndBudgetsWithoutSubscribing() {
        assertThrows(NullPointerException.class, () -> new TerminalParentCloseWatcher(null, terminal, WAIT));
        assertThrows(NullPointerException.class, () -> new TerminalParentCloseWatcher(parent, null, WAIT));
        assertThrows(NullPointerException.class, () -> new TerminalParentCloseWatcher(parent, terminal, null));
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofNanos(-1), Duration.ofSeconds(Long.MAX_VALUE))) {
            assertThrows(IllegalArgumentException.class,
                () -> new TerminalParentCloseWatcher(parent, terminal, invalid));
        }
        verifyNoInteractions(parent, terminal);
    }

    @Test
    void shouldRegisterOnceAndDetachWithoutClosingTerminalWhileParentStaysOpen() throws Exception {
        TerminalParentCloseWatcher watcher = watcher();
        verifyNoInteractions(parent, terminal);
        watcher.start();
        watcher.start();
        watcher.detachAndAwait(WAIT);
        watcher.detachAndAwait(WAIT);
        verify(parent, times(1)).addCloseFutureListener(any());
        verify(parent, times(1)).removeCloseFutureListener(registered.get());
        registered.get().operationComplete(closed);
        closed.setClosed();
        verifyNoInteractions(terminal);
        assertThrows(IllegalStateException.class, watcher::start);
    }

    @Test
    void shouldAllowDetachBeforeStartWithoutRegisteringAnything() throws Exception {
        TerminalParentCloseWatcher watcher = watcher();
        watcher.detachAndAwait(WAIT);
        assertThrows(IllegalStateException.class, watcher::start);
        verifyNoInteractions(parent, terminal);
    }

    @Test
    void shouldHandleAlreadyClosedParentOnSeparateVirtualWorkerAndIgnoreDuplicateNotifications() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        doAnswer(invocation -> {
            worker.set(Thread.currentThread());
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(terminal).close(WAIT);
        closed.setClosed();
        TerminalParentCloseWatcher watcher = watcher();
        try {
            watcher.start();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertTrue(worker.get().isVirtual());
            assertNotSame(Thread.currentThread(), worker.get());
            registered.get().operationComplete(closed);
            registered.get().operationComplete(closed);
        } finally {
            release.countDown();
            watcher.detachAndAwait(WAIT);
        }
        assertFalse(worker.get().isAlive());
        verify(terminal, times(1)).close(WAIT);
    }

    @Test
    void shouldPreserveTaskAfterWaitTimeoutAndPermitAnotherWait() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        doAnswer(invocation -> {
            worker.set(Thread.currentThread());
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(terminal).close(WAIT);
        TerminalParentCloseWatcher watcher = watcher();
        watcher.start();
        closed.setClosed();
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            UncheckedIOException failure = assertThrows(UncheckedIOException.class,
                () -> watcher.detachAndAwait(Duration.ofMillis(20)));
            assertInstanceOf(SocketTimeoutException.class, failure.getCause());
            assertTrue(worker.get().isAlive());
            assertFalse(worker.get().isInterrupted());
            registered.get().operationComplete(closed);
        } finally {
            release.countDown();
            watcher.detachAndAwait(WAIT);
        }
        assertFalse(worker.get().isAlive());
        verify(terminal, times(1)).close(WAIT);
    }

    @Test
    void shouldNotCancelWorkerWhenWaitingCallerIsInterrupted() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        doAnswer(invocation -> {
            worker.set(Thread.currentThread());
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(terminal).close(WAIT);
        TerminalParentCloseWatcher watcher = watcher();
        watcher.start();
        closed.setClosed();
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> watcher.detachAndAwait(WAIT));
            assertTrue(worker.get().isAlive());
            assertFalse(worker.get().isInterrupted());
        } finally {
            Thread.interrupted();
            release.countDown();
            watcher.detachAndAwait(WAIT);
        }
        assertFalse(worker.get().isAlive());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldExposeOriginalBackgroundFailure(boolean severe) throws Exception {
        Throwable original = severe ? new AssertionError("Synthetic severe cleanup failure")
            : new IllegalStateException("Synthetic cleanup failure");
        doAnswer(invocation -> {
            throw original;
        }).when(terminal).close(WAIT);
        TerminalParentCloseWatcher watcher = watcher();
        watcher.start();
        closed.setClosed();
        if (severe) {
            assertSame(original, assertThrows(AssertionError.class, () -> watcher.detachAndAwait(WAIT)));
        } else {
            assertSame(original, assertThrows(IllegalStateException.class, () -> watcher.detachAndAwait(WAIT)));
        }
        verify(terminal).close(WAIT);
    }

    @Test
    void shouldKeepBackgroundInterruptionDistinctFromCallerInterruption() throws Exception {
        InterruptedException original = new InterruptedException("Synthetic worker interruption");
        doThrow(original).when(terminal).close(WAIT);
        TerminalParentCloseWatcher watcher = watcher();
        watcher.start();
        closed.setClosed();
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> watcher.detachAndAwait(WAIT));
        assertSame(original, failure.getCause());
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void shouldRejectWorkerWaitingForItselfAndExposeThatFailureToOwner() throws Exception {
        TerminalParentCloseWatcher watcher = watcher();
        doAnswer(invocation -> {
            watcher.detachAndAwait(WAIT);
            return null;
        }).when(terminal).close(WAIT);
        watcher.start();
        closed.setClosed();
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> watcher.detachAndAwait(WAIT));
        assertTrue(failure.getMessage().contains("cannot wait for itself"));
    }

    @Test
    void shouldValidateWaitBudgetBeforeDetachingListener() throws Exception {
        TerminalParentCloseWatcher watcher = watcher();
        watcher.start();
        assertThrows(NullPointerException.class, () -> watcher.detachAndAwait(null));
        assertThrows(IllegalArgumentException.class, () -> watcher.detachAndAwait(Duration.ZERO));
        verify(parent, never()).removeCloseFutureListener(any());
        closed.setClosed();
        watcher.detachAndAwait(WAIT);
        verify(terminal).close(WAIT);
    }

    @RepeatedTest(10)
    void shouldEitherAwaitRacingCleanupOrPreventItFromStartingAfterDetach() throws Exception {
        TerminalParentCloseWatcher watcher = watcher();
        watcher.start();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> notification = executor.submit(() -> {
                start.await();
                closed.setClosed();
                return null;
            });
            Future<?> detaching = executor.submit(() -> {
                start.await();
                watcher.detachAndAwait(WAIT);
                return null;
            });
            start.countDown();
            notification.get(5, TimeUnit.SECONDS);
            detaching.get(5, TimeUnit.SECONDS);
        }
        registered.get().operationComplete(closed);
        watcher.detachAndAwait(WAIT);
        verify(terminal, atMostOnce()).close(WAIT);
    }

    private TerminalParentCloseWatcher watcher() {
        return new TerminalParentCloseWatcher(parent, terminal, WAIT);
    }
}
