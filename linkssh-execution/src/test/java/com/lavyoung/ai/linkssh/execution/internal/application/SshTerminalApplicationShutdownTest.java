package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.*;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证应用停止时的批量资源回收、失败保留、中断与打开竞争边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(10)
class SshTerminalApplicationShutdownTest {
    private static final Duration WAIT = Duration.ofSeconds(3);
    private final UUID caller = UUID.randomUUID();
    private final SshSessionManagement sessions = mock(SshSessionManagement.class);
    private final SshTerminalPort terminals = mock(SshTerminalPort.class);
    private final SshTerminalApplicationService service =
        new SshTerminalApplicationService(sessions, terminals, 4, WAIT);

    @Test
    void shouldCloseEveryChannelOnceAndKeepServiceStopped() throws Exception {
        SshTerminalPort.Channel first = mock(SshTerminalPort.Channel.class);
        SshTerminalPort.Channel second = mock(SshTerminalPort.Channel.class);
        SshTerminalManagement.OpenCommand command = prepare(first);
        service.open(command);
        service.open(prepare(second));
        service.close();
        service.close();
        verify(first).close(any(Duration.class));
        verify(second).close(any(Duration.class));
        assertEquals(SshTerminalManagement.OpenRejection.SESSION_NOT_AVAILABLE, service.open(command));
        verify(terminals).open(command.sessionId(), command.size(), WAIT);
        verify(sessions, never()).disconnect(any(), any(), any());
    }

    @Test
    void shouldContinueAfterFailureAndRetryOnlyRegistrationWhoseCleanupFailed() throws Exception {
        SshTerminalPort.Channel failed = mock(SshTerminalPort.Channel.class);
        SshTerminalPort.Channel succeeded = mock(SshTerminalPort.Channel.class);
        service.open(prepare(failed));
        service.open(prepare(succeeded));
        IllegalStateException original = new IllegalStateException("Synthetic close failure");
        doThrow(original).doNothing().when(failed).close(any(Duration.class));
        assertSame(original, assertThrows(IllegalStateException.class, service::close));
        verify(succeeded).close(any(Duration.class));
        service.close();
        verify(failed, times(2)).close(any(Duration.class));
        verify(succeeded, times(1)).close(any(Duration.class));
    }

    @Test
    void shouldPrioritizeErrorAndRetainOtherCleanupFailureRegardlessOfSnapshotOrder() throws Exception {
        SshTerminalPort.Channel first = mock(SshTerminalPort.Channel.class);
        SshTerminalPort.Channel second = mock(SshTerminalPort.Channel.class);
        service.open(prepare(first));
        service.open(prepare(second));
        IllegalStateException ordinary = new IllegalStateException("Synthetic ordinary close failure");
        AssertionError severe = new AssertionError("Synthetic severe close failure");
        doThrow(ordinary).when(first).close(any(Duration.class));
        doThrow(severe).when(second).close(any(Duration.class));
        assertSame(severe, assertThrows(AssertionError.class, service::close));
        assertArrayEquals(new Throwable[]{ordinary}, severe.getSuppressed());
        verify(first).close(any(Duration.class));
        verify(second).close(any(Duration.class));
    }

    @Test
    void shouldAvoidSelfSuppressionWhenTwoChannelsThrowSameFailure() throws Exception {
        IllegalStateException original = new IllegalStateException("Synthetic shared failure");
        for (int index = 0; index < 2; index++) {
            SshTerminalPort.Channel channel = mock(SshTerminalPort.Channel.class);
            service.open(prepare(channel));
            doThrow(original).when(channel).close(any(Duration.class));
        }
        assertSame(original, assertThrows(IllegalStateException.class, service::close));
        assertEquals(0, original.getSuppressed().length);
    }

    @Test
    void shouldClearInterruptDuringNecessaryCleanupThenRestoreAndPropagateIt() throws Exception {
        SshTerminalPort.Channel channel = mock(SshTerminalPort.Channel.class);
        service.open(prepare(channel));
        doAnswer(invocation -> {
            assertFalse(Thread.currentThread().isInterrupted());
            return null;
        }).when(channel).close(any(Duration.class));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, service::close);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        service.close();
        verify(channel, times(1)).close(any(Duration.class));
    }

    @Test
    void shouldContinueOtherCleanupAfterInterruptedChannelAndRetainInterrupt() throws Exception {
        SshTerminalPort.Channel first = mock(SshTerminalPort.Channel.class);
        SshTerminalPort.Channel second = mock(SshTerminalPort.Channel.class);
        service.open(prepare(first));
        service.open(prepare(second));
        InterruptedException original = new InterruptedException("Synthetic cleanup cancellation");
        AtomicInteger attempts = new AtomicInteger();
        for (SshTerminalPort.Channel channel : List.of(first, second)) {
            doAnswer(invocation -> {
                assertFalse(Thread.currentThread().isInterrupted());
                if (attempts.incrementAndGet() == 1) {
                    Thread.currentThread().interrupt();
                    throw original;
                }
                return null;
            }).when(channel).close(any(Duration.class));
        }
        try {
            assertSame(original, assertThrows(InterruptedException.class, service::close));
            assertEquals(2, attempts.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        service.close();
        assertEquals(3, attempts.get());
    }

    @Test
    void shouldShareOneBudgetAcrossChannelsAndKeepEveryBudgetPositive() throws Exception {
        java.util.ArrayList<Duration> budgets = new java.util.ArrayList<>();
        for (int index = 0; index < 3; index++) {
            SshTerminalPort.Channel channel = mock(SshTerminalPort.Channel.class);
            service.open(prepare(channel));
            doAnswer(invocation -> {
                budgets.add(invocation.getArgument(0));
                return null;
            }).when(channel).close(any(Duration.class));
        }
        service.close();
        assertEquals(3, budgets.size());
        Duration previous = WAIT;
        for (Duration budget : budgets) {
            assertTrue(budget.isPositive());
            assertTrue(budget.compareTo(previous) <= 0);
            previous = budget;
        }
    }

    @Test
    void shouldPreserveInterruptEvenWhenNoActiveChannelsExist() {
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, service::close);
            assertTrue(Thread.currentThread().isInterrupted());
            verifyNoInteractions(terminals, sessions);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void shouldRejectCleanupBudgetThatCannotBeExpressedAsNanos() {
        assertThrows(IllegalArgumentException.class,
            () -> new SshTerminalApplicationService(sessions, terminals, 1, Duration.ofSeconds(Long.MAX_VALUE)));
        verifyNoInteractions(terminals, sessions);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldWaitForLateCandidateCleanupAndRetainWaitInterruption(boolean interruptWait) throws Exception {
        SshTerminalPort.Channel late = mock(SshTerminalPort.Channel.class);
        CountDownLatch opening = new CountDownLatch(1);
        CountDownLatch finishOpen = new CountDownLatch(1);
        SshTerminalManagement.OpenCommand command = prepareLate(late, opening, finishOpen);
        CountDownLatch cleaning = new CountDownLatch(1);
        CountDownLatch finishCleanup = new CountDownLatch(1);
        AtomicReference<Thread> shutdownThread = new AtomicReference<>();
        doAnswer(invocation -> {
            cleaning.countDown();
            assertTrue(finishCleanup.await(5, TimeUnit.SECONDS));
            return null;
        }).when(late).close(WAIT);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<SshTerminalManagement.OpenResult> result = executor.submit(() -> service.open(command));
            try {
                assertTrue(opening.await(5, TimeUnit.SECONDS));
                Future<Boolean> shutdown = executor.submit(() -> {
                    shutdownThread.set(Thread.currentThread());
                    try {
                        service.close();
                        assertFalse(interruptWait, "Shutdown must propagate observed interruption");
                        return Thread.currentThread().isInterrupted();
                    } catch (InterruptedException failure) {
                        assertTrue(interruptWait);
                        return Thread.currentThread().isInterrupted();
                    }
                });
                awaitShutdownWait(shutdownThread);
                if (interruptWait) {
                    shutdownThread.get().interrupt();
                }
                assertFalse(shutdown.isDone());
                verifyNoInteractions(late);
                finishOpen.countDown();
                assertTrue(cleaning.await(3, TimeUnit.SECONDS));
                assertFalse(shutdown.isDone(), "Shutdown must also await candidate compensation");
                finishCleanup.countDown();
                assertEquals(SshTerminalManagement.OpenRejection.SESSION_NOT_AVAILABLE,
                    result.get(5, TimeUnit.SECONDS));
                assertEquals(interruptWait, shutdown.get(5, TimeUnit.SECONDS));
                verify(late).close(WAIT);
                service.close();
            } finally {
                finishOpen.countDown();
                finishCleanup.countDown();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldReportUnfinishedOpeningOnTimeoutAndAllowLateCompensation(boolean failFirstClose) throws Exception {
        SshTerminalApplicationService shortBudget =
            new SshTerminalApplicationService(sessions, terminals, 1, Duration.ofMillis(100));
        SshTerminalPort.Channel late = mock(SshTerminalPort.Channel.class);
        IllegalStateException firstFailure = new IllegalStateException("Late candidate cleanup failed");
        if (failFirstClose) {
            doThrow(firstFailure).doNothing().when(late).close(any(Duration.class));
        }
        CountDownLatch opening = new CountDownLatch(1);
        CountDownLatch finishOpen = new CountDownLatch(1);
        SshTerminalManagement.OpenCommand command = prepareLate(late, opening, finishOpen);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<SshTerminalManagement.OpenResult> result = executor.submit(() -> shortBudget.open(command));
            try {
                assertTrue(opening.await(3, TimeUnit.SECONDS));
                IllegalStateException failure = assertThrows(IllegalStateException.class, shortBudget::close);
                assertTrue(failure.getMessage().contains("opening operations"));
                assertFalse(result.isDone());
                verifyNoInteractions(late);
                finishOpen.countDown();
                if (failFirstClose) {
                    ExecutionException failed = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
                    assertSame(firstFailure, failed.getCause());
                } else {
                    assertEquals(SshTerminalManagement.OpenRejection.SESSION_NOT_AVAILABLE,
                        result.get(5, TimeUnit.SECONDS));
                }
                verify(late).close(Duration.ofMillis(100));
                shortBudget.close();
                shortBudget.close();
                verify(late, times(failFirstClose ? 2 : 1)).close(any(Duration.class));
                verify(terminals, times(1)).open(command.sessionId(), command.size(), WAIT);
                verify(sessions, never()).disconnect(any(), any(), any());
            } finally {
                finishOpen.countDown();
            }
        }
    }

    static List<Throwable> cleanupFailures() {
        return List.of(new IllegalStateException("Initial compensation failed"),
            new InterruptedException("Opening thread interrupted"), new AssertionError("Severe cleanup failure"));
    }

    @ParameterizedTest
    @MethodSource("cleanupFailures")
    void shouldReportLateCleanupFailureToWaitingShutdownAndRetryOnlyOnNextShutdown(Throwable original) throws Exception {
        SshTerminalPort.Channel late = mock(SshTerminalPort.Channel.class);
        IllegalStateException retry = new IllegalStateException("Retry failed");
        doThrow(original).doThrow(retry).doNothing().when(late).close(any(Duration.class));
        CountDownLatch opening = new CountDownLatch(1);
        CountDownLatch finishOpen = new CountDownLatch(1);
        AtomicReference<Thread> shutdownThread = new AtomicReference<>();
        SshTerminalManagement.OpenCommand command = prepareLate(late, opening, finishOpen);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<SshTerminalManagement.OpenResult> result = executor.submit(() -> service.open(command));
            try {
                assertTrue(opening.await(3, TimeUnit.SECONDS));
                Future<Void> shutdown = executor.submit(() -> {
                    shutdownThread.set(Thread.currentThread());
                    service.close();
                    return null;
                });
                awaitShutdownWait(shutdownThread);
                finishOpen.countDown();
                ExecutionException openFailure = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
                assertSame(original, openFailure.getCause());
                ExecutionException failed = assertThrows(ExecutionException.class, () -> shutdown.get(5, TimeUnit.SECONDS));
                if (original instanceof Error) {
                    assertSame(original, failed.getCause());
                } else {
                    assertSame(original, assertInstanceOf(IllegalStateException.class, failed.getCause()).getCause());
                }
                assertFalse(shutdownThread.get().isInterrupted());
                verify(late, times(1)).close(any(Duration.class));
                assertSame(retry, assertThrows(IllegalStateException.class, service::close));
                verify(late, times(2)).close(any(Duration.class));
                service.close();
                service.close();
                verify(late, times(3)).close(any(Duration.class));
            } finally {
                finishOpen.countDown();
            }
        }
    }

    private static void awaitShutdownWait(AtomicReference<Thread> worker) throws InterruptedException {
        long started = System.nanoTime();
        while (worker.get() == null || worker.get().getState() != Thread.State.TIMED_WAITING) {
            if (System.nanoTime() - started >= WAIT.toNanos()) {
                fail("Shutdown worker did not enter the registry wait");
            }
            Thread.sleep(1);
        }
    }

    private SshTerminalManagement.OpenCommand prepare(SshTerminalPort.Channel channel) throws Exception {
        SshTerminalManagement.OpenCommand command = connectedParent();
        when(terminals.open(command.sessionId(), command.size(), WAIT)).thenReturn(Optional.of(channel));
        return command;
    }

    private SshTerminalManagement.OpenCommand prepareLate(SshTerminalPort.Channel channel, CountDownLatch opening,
                                                          CountDownLatch finishOpen) throws Exception {
        SshTerminalManagement.OpenCommand command = connectedParent();
        when(terminals.open(command.sessionId(), command.size(), WAIT)).thenAnswer(invocation -> {
            opening.countDown();
            assertTrue(finishOpen.await(5, TimeUnit.SECONDS));
            return Optional.of(channel);
        });
        return command;
    }

    private SshTerminalManagement.OpenCommand connectedParent() {
        SshSessionId parent = SshSessionId.newId();
        SshTerminalSize size = new SshTerminalSize(80, 24);
        when(sessions.findStatus(caller, parent)).thenReturn(Optional.of(SshSessionStatus.CONNECTED));
        return new SshTerminalManagement.OpenCommand(caller, parent, size, WAIT);
    }
}
