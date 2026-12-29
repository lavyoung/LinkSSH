package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.task.AsyncTaskExecutor;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证完整任务先登记再执行、并发去重、有界结果和单次诊断。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalCleanupCoordinatorTest {
    private final SshTerminalStreamService streams = mock(SshTerminalStreamService.class);
    private final SshTerminalCleanupDiagnostics diagnostics = mock(SshTerminalCleanupDiagnostics.class);
    private final List<Runnable> submitted = new CopyOnWriteArrayList<>();
    private final AsyncTaskExecutor executor = submitted::add;
    private final SshTerminalCleanupCoordinator cleanup = create(2, executor);

    @Test
    void invalidDependenciesAndBudgetsAreRejectedBeforeSubmission() {
        assertThrows(IllegalArgumentException.class, () -> create(0, executor));
        assertThrows(IllegalArgumentException.class, () -> create(-1, executor));
        assertThrows(NullPointerException.class, () -> create(1, null));
        assertThrows(NullPointerException.class, () -> new SshTerminalCleanupCoordinator(1, null, executor, streams, diagnostics));
        assertThrows(NullPointerException.class, () -> new SshTerminalCleanupCoordinator(1, Duration.ofSeconds(1), executor, null, diagnostics));
        assertThrows(NullPointerException.class, () -> new SshTerminalCleanupCoordinator(1, Duration.ofSeconds(1), executor, streams, null));
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofNanos(-1))) {
            assertThrows(IllegalArgumentException.class,
                () -> new SshTerminalCleanupCoordinator(1, invalid, executor, streams, diagnostics));
        }
        assertThrows(ArithmeticException.class, () -> new SshTerminalCleanupCoordinator(1,
            Duration.ofSeconds(Long.MAX_VALUE), executor, streams, diagnostics));
        assertThrows(NullPointerException.class, () -> cleanup.submit(null, CloseReason.EXPLICIT));
        assertThrows(NullPointerException.class, () -> cleanup.submit(reservation(), null));
        assertEquals(0, cleanup.size());
        assertTrue(submitted.isEmpty());
    }

    @Test
    void resultIsOwnedBeforeExecutionAndRemainsBoundedUntilConsumed() throws Exception {
        SshTerminalCleanupCoordinator one = create(1, executor);
        Reservation entry = reservation();
        assertTrue(one.submit(entry, CloseReason.EXPLICIT));
        assertFalse(one.submit(entry, CloseReason.EXPLICIT));
        assertFalse(one.submit(reservation(), CloseReason.EXPLICIT));
        assertEquals(0, one.collect());
        submitted.getFirst().run();
        assertEquals(1, one.size());
        assertFalse(one.submit(entry, CloseReason.EXPLICIT));
        assertEquals(1, one.collect());
        assertEquals(0, one.collect());
        assertEquals(0, one.size());
        verify(streams).close(eq(entry), eq(CloseReason.EXPLICIT), any(Duration.class));
        verifyNoInteractions(diagnostics);
    }

    @Test
    void immediateCompletionDoesNotRequireASeparateHandoff() throws Exception {
        SshTerminalCleanupCoordinator direct = create(1, Runnable::run);
        assertTrue(direct.submit(reservation(), CloseReason.EXPLICIT));
        assertEquals(1, direct.size());
        assertEquals(1, direct.collect());
        assertEquals(0, direct.size());
        verify(streams).close(any(Reservation.class), eq(CloseReason.EXPLICIT), any(Duration.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectedOrFatalSubmissionRollsBackOnlyAnUnstartedTask(boolean fatal) {
        RuntimeException rejected = new RejectedExecutionException("Synthetic rejection");
        AssertionError severe = new AssertionError("Synthetic fatal submission");
        AsyncTaskExecutor broken = task -> {
            submitted.add(task);
            if (fatal) throw severe;
            throw rejected;
        };
        SshTerminalCleanupCoordinator owner = create(1, broken);
        if (fatal) {
            assertSame(severe, assertThrows(AssertionError.class, () -> owner.submit(reservation(), CloseReason.EXPLICIT)));
        } else {
            assertSame(rejected, assertThrows(RejectedExecutionException.class, () -> owner.submit(reservation(), CloseReason.EXPLICIT)));
        }
        assertEquals(0, owner.size());
        submitted.getFirst().run();
        verifyNoInteractions(streams, diagnostics);
    }

    @Test
    void lateRejectedCallbackCannotExecuteOrRemoveTheNextTask() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AsyncTaskExecutor intermittent = task -> {
            submitted.add(task);
            if (calls.getAndIncrement() == 0) throw new RejectedExecutionException();
        };
        SshTerminalCleanupCoordinator owner = create(1, intermittent);
        Reservation entry = reservation();
        assertThrows(RejectedExecutionException.class, () -> owner.submit(entry, CloseReason.EXPLICIT));
        assertTrue(owner.submit(entry, CloseReason.EXPLICIT));
        submitted.getFirst().run();
        assertEquals(1, owner.size());
        verifyNoInteractions(streams);
        submitted.getLast().run();
        assertEquals(1, owner.collect());
        verify(streams).close(eq(entry), eq(CloseReason.EXPLICIT), any(Duration.class));
    }

    @Test
    void anExecutorFailureAfterExecutionDoesNotLoseTheOwnedResult() {
        RuntimeException raw = new IllegalStateException("Synthetic executor contract failure");
        SshTerminalCleanupCoordinator owner = create(1, task -> {
            task.run();
            throw raw;
        });
        assertSame(raw, assertThrows(IllegalStateException.class,
            () -> owner.submit(reservation(), CloseReason.EXPLICIT)));
        assertEquals(1, owner.size());
        assertEquals(1, owner.collect());
    }

    @Test
    void taskFailureIsDiagnosedOnceAndKeepsTheOriginalExceptionTree() throws Exception {
        Reservation entry = reservation();
        IllegalStateException raw = new IllegalStateException("Synthetic close failure");
        raw.addSuppressed(new IllegalArgumentException("Synthetic related failure"));
        doThrow(raw).when(streams).close(eq(entry), any(), any());
        assertTrue(cleanup.submit(entry, CloseReason.ATTACH_TIMEOUT));
        submitted.getFirst().run();
        assertEquals(1, cleanup.collect());
        assertEquals(0, cleanup.collect());
        verify(diagnostics).recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT);
        assertEquals(1, raw.getSuppressed().length);
    }

    @Test
    void diagnosticFailureRetainsItsTaskAndDoesNotSkipOtherResults() throws Exception {
        Reservation first = reservation();
        Reservation second = reservation();
        RuntimeException raw = new IllegalStateException("Synthetic close failure");
        RuntimeException broken = new IllegalStateException("Synthetic diagnostic failure");
        doThrow(raw).when(streams).close(eq(first), any(), any());
        when(diagnostics.recordAndGenerateErrorId(raw, first, CloseReason.EXPLICIT)).thenThrow(broken);
        cleanup.submit(first, CloseReason.EXPLICIT);
        cleanup.submit(second, CloseReason.EXPLICIT);
        submitted.forEach(Runnable::run);
        assertSame(broken, assertThrows(IllegalStateException.class, cleanup::collect));
        assertEquals(1, cleanup.size());
        doReturn(UUID.randomUUID()).when(diagnostics).recordAndGenerateErrorId(raw, first, CloseReason.EXPLICIT);
        assertEquals(1, cleanup.collect());
        assertEquals(0, cleanup.size());
    }

    @Test
    void multipleCallersSubmitOneTaskForTheSameOperation() throws Exception {
        Reservation entry = reservation();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> outcomes = new ArrayList<>();
            for (int index = 0; index < 12; index++) {
                outcomes.add(callers.submit(() -> {
                    start.await();
                    return cleanup.submit(entry, CloseReason.EXPLICIT);
                }));
            }
            start.countDown();
            int accepted = 0;
            for (Future<Boolean> outcome : outcomes) {
                if (outcome.get(3, TimeUnit.SECONDS)) accepted++;
            }
            assertEquals(1, accepted);
        }
        assertEquals(1, submitted.size());
    }

    @Test
    void concurrentCollectorsPublishOneDiagnosticAndOneConsumption() throws Exception {
        Reservation entry = reservation();
        RuntimeException raw = new IllegalStateException("Synthetic close failure");
        doThrow(raw).when(streams).close(eq(entry), any(), any());
        cleanup.submit(entry, CloseReason.EXPLICIT);
        submitted.getFirst().run();
        try (ExecutorService collectors = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> outcomes = new ArrayList<>();
            for (int index = 0; index < 12; index++) outcomes.add(collectors.submit(cleanup::collect));
            int consumed = 0;
            for (Future<Integer> outcome : outcomes) consumed += outcome.get(3, TimeUnit.SECONDS);
            assertEquals(1, consumed);
        }
        verify(diagnostics).recordAndGenerateErrorId(raw, entry, CloseReason.EXPLICIT);
    }

    @Test
    void executingWorkerCannotBeCollectedBeforeItActuallyExits() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            release.await();
            return null;
        }).when(streams)
            .close(any(Reservation.class), any(CloseReason.class), any(Duration.class));
        cleanup.submit(reservation(), CloseReason.EXPLICIT);
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> task = workers.submit(submitted.getFirst());
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertEquals(0, cleanup.collect());
                assertEquals(1, cleanup.size());
            } finally {
                release.countDown();
            }
            task.get(3, TimeUnit.SECONDS);
            assertEquals(1, cleanup.collect());
        }
    }

    @Test
    void shutdownBudgetIsDeductedAtExecutionAndCappedByTheCleanupBudget() throws Exception {
        Reservation entry = reservation();
        long budget = TimeUnit.SECONDS.toNanos(3);
        long started = System.nanoTime() - TimeUnit.SECONDS.toNanos(1);
        assertTrue(cleanup.submitShutdown(entry, started, budget));
        submitted.getFirst().run();
        verify(streams).close(eq(entry), eq(CloseReason.SHUTDOWN),
            argThat(timeout -> timeout.isPositive() && timeout.compareTo(Duration.ofSeconds(2)) < 0));
        assertEquals(1, cleanup.collect());
        assertFalse(cleanup.submitShutdown(reservation(), System.nanoTime(), 0));
        assertFalse(cleanup.submitShutdown(reservation(), started, 1));
    }

    @Test
    void expiredWorkerBudgetAvoidsSshAndRetainsTheFailureUntilObserved() throws Exception {
        SshTerminalCleanupCoordinator brief = new SshTerminalCleanupCoordinator(1, Duration.ofMillis(50),
            executor, streams, diagnostics);
        Reservation entry = reservation();
        assertTrue(brief.submit(entry, CloseReason.ATTACH_TIMEOUT));
        Thread.sleep(80);
        submitted.getFirst().run();
        assertEquals(1, brief.size());
        assertEquals(1, brief.collect());
        verifyNoInteractions(streams);
        verify(diagnostics).recordAndGenerateErrorId(any(TimeoutException.class), eq(entry), eq(CloseReason.ATTACH_TIMEOUT));
    }

    @Test
    void interruptedCollectorKeepsItsFlagAndUnconsumedResult() {
        cleanup.submit(reservation(), CloseReason.EXPLICIT);
        submitted.getFirst().run();
        Thread.currentThread().interrupt();
        try {
            assertEquals(0, cleanup.collect());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, cleanup.size());
        } finally {
            Thread.interrupted();
        }
        assertEquals(1, cleanup.collect());
    }

    private SshTerminalCleanupCoordinator create(int capacity, AsyncTaskExecutor executor) {
        return new SshTerminalCleanupCoordinator(capacity, Duration.ofSeconds(5), executor, streams, diagnostics);
    }

    private static Reservation reservation() {
        return new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId());
    }
}
