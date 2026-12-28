package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Accepted;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Completion;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Skipped;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupObservation.Failed;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupObservation.Succeeded;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupResults.Completed;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupResults.Entry;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupSubmission.HandoffFailure;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupTasks.Rejection;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupTasks.Ticket;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证清理提交入口的结果占位、拒绝回退、句柄交接及真实任务执行。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalCleanupSubmissionTest {

    private final SshTerminalCleanupDiagnostics diagnostics = mock(SshTerminalCleanupDiagnostics.class);
    private final SshTerminalCleanupResults results = new SshTerminalCleanupResults(1, diagnostics);
    private final SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(SshTerminalTaskConfiguration.class, SshTerminalCleanupDiagnostics.class)
        .withPropertyValues("spring.profiles.active=desktop-local", "linkssh.ssh.terminal.max-terminals=1");

    @Test
    void invalidDependenciesAndArgumentsDoNotReserveOrSubmit() {
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
        assertThrows(NullPointerException.class, () -> new SshTerminalCleanupSubmission(null, dispatcher));
        assertThrows(NullPointerException.class, () -> new SshTerminalCleanupSubmission(results, null));
        SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(results, dispatcher);
        assertThrows(NullPointerException.class, () -> submission.submit(null, CloseReason.SHUTDOWN, () -> null));
        assertThrows(NullPointerException.class, () -> submission.submit(reservation(), null, () -> null));
        assertThrows(NullPointerException.class, () -> submission.submit(reservation(), CloseReason.SHUTDOWN, null));
        assertEquals(0, results.size());
        assertEquals(0, tasks.size());
        verifyNoInteractions(executor, diagnostics);
    }

    @Test
    void duplicateOrFullResultRegistrationPreventsCallingTheDispatcher() {
        SshTerminalCleanupDispatcher dispatcher = mock(SshTerminalCleanupDispatcher.class);
        SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(results, dispatcher);
        Reservation first = reservation();
        Entry original = results.reserve(first, CloseReason.ATTACH_TIMEOUT).orElseThrow();
        assertFalse(submission.submit(first, CloseReason.SHUTDOWN, () -> null));
        assertFalse(submission.submit(reservation(), CloseReason.ATTACH_TIMEOUT, () -> null));
        assertEquals(List.of(original), results.snapshot());
        verifyNoInteractions(dispatcher, diagnostics);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void taskRejectionReleasesOnlyTheNewResultPosition(boolean sameOperation) {
        Reservation original = reservation();
        Ticket ticket = assertInstanceOf(Ticket.class, tasks.reserve(original));
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        SshTerminalCleanupSubmission submission = submission(executor);
        Reservation requested = sameOperation ? original : reservation();
        assertFalse(submission.submit(requested, CloseReason.ATTACH_TIMEOUT, () -> null));
        assertEquals(0, results.size());
        assertEquals(1, tasks.size());
        assertTrue(tasks.rejected(ticket));
        verifyNoInteractions(executor, diagnostics);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void runtimeSubmissionFailurePreservesTheCauseAndReleasesBothRegistrations(boolean rejected) {
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        RuntimeException raw = rejected ? new RejectedExecutionException("Synthetic executor rejection")
            : new IllegalStateException("Synthetic submission failure");
        IOException related = new IOException("Synthetic related failure");
        raw.addSuppressed(related);
        when(executor.submit(org.mockito.ArgumentMatchers.<Callable<Void>>any())).thenThrow(raw);
        AtomicInteger calls = new AtomicInteger();
        SshTerminalCleanupSubmission submission = submission(executor);
        assertSame(raw, assertThrows(RuntimeException.class,
            () -> submission.submit(reservation(), CloseReason.SHUTDOWN, () -> {
                calls.incrementAndGet();
                return null;
            })));
        assertEquals(0, calls.get());
        assertEquals(0, tasks.size());
        assertEquals(0, results.size());
        assertArrayEquals(new Throwable[]{related}, raw.getSuppressed());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void rollbackFailureIsSuppressedAndDoesNotRemoveAReplacementPosition() {
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        Reservation reservation = reservation();
        RuntimeException raw = new RejectedExecutionException("Synthetic rejection");
        AtomicReference<Entry> replacement = new AtomicReference<>();
        when(executor.submit(org.mockito.ArgumentMatchers.<Callable<Void>>any())).thenAnswer(invocation -> {
            assertTrue(results.rejected(results.snapshot().getFirst()));
            replacement.set(results.reserve(reservation, CloseReason.SHUTDOWN).orElseThrow());
            throw raw;
        });
        SshTerminalCleanupSubmission submission = submission(executor);
        assertSame(raw, assertThrows(RejectedExecutionException.class,
            () -> submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, () -> null)));
        assertEquals(1, raw.getSuppressed().length);
        assertInstanceOf(IllegalStateException.class, raw.getSuppressed()[0]);
        assertEquals(List.of(replacement.get()), results.snapshot());
        assertEquals(0, tasks.size());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void skippedSubmissionReportsAnInvalidRollbackWithoutRemovingTheReplacement() {
        SshTerminalCleanupDispatcher dispatcher = mock(SshTerminalCleanupDispatcher.class);
        Reservation reservation = reservation();
        AtomicReference<Entry> replacement = new AtomicReference<>();
        when(dispatcher.submit(eq(reservation), any())).thenAnswer(invocation -> {
            assertTrue(results.rejected(results.snapshot().getFirst()));
            replacement.set(results.reserve(reservation, CloseReason.SHUTDOWN).orElseThrow());
            return new Skipped(Rejection.CAPACITY_EXCEEDED);
        });
        SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(results, dispatcher);
        assertThrows(IllegalStateException.class,
            () -> submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, () -> null));
        assertEquals(List.of(replacement.get()), results.snapshot());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void fatalSubmissionFailureRetainsTheResultPositionWithoutPretendingItWasRejected() {
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        AssertionError raw = new AssertionError("Synthetic fatal submission failure");
        when(executor.submit(org.mockito.ArgumentMatchers.<Callable<Void>>any())).thenThrow(raw);
        SshTerminalCleanupSubmission submission = submission(executor);
        assertSame(raw, assertThrows(AssertionError.class,
            () -> submission.submit(reservation(), CloseReason.SHUTDOWN, () -> null)));
        assertEquals(1, results.size());
        assertEquals(0, tasks.size());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void staleHandoffPreservesTheAcceptedHandleAndDoesNotRemoveTheReplacement() {
        SshTerminalCleanupDispatcher dispatcher = mock(SshTerminalCleanupDispatcher.class);
        Completion completion = mock(Completion.class);
        Reservation reservation = reservation();
        AtomicReference<Entry> original = new AtomicReference<>();
        AtomicReference<Entry> replacement = new AtomicReference<>();
        when(dispatcher.submit(eq(reservation), any())).thenAnswer(invocation -> {
            original.set(results.snapshot().getFirst());
            assertTrue(results.rejected(original.get()));
            replacement.set(results.reserve(reservation, CloseReason.SHUTDOWN).orElseThrow());
            return new Accepted(completion);
        });
        SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(results, dispatcher);
        HandoffFailure failure = assertThrows(HandoffFailure.class,
            () -> submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, () -> null));
        assertSame(original.get(), failure.entry());
        assertSame(completion, failure.completion());
        assertNull(failure.getCause());
        assertEquals(List.of(replacement.get()), results.snapshot());
        verify(dispatcher).submit(eq(reservation), any());
        verifyNoInteractions(completion, diagnostics);
    }

    @Test
    void handoffExceptionPreservesTheOriginalCauseAndAcceptedHandle() {
        SshTerminalCleanupResults positions = spy(results);
        SshTerminalCleanupDispatcher dispatcher = mock(SshTerminalCleanupDispatcher.class);
        Completion completion = mock(Completion.class);
        RuntimeException raw = new IllegalStateException("Synthetic handoff failure");
        when(dispatcher.submit(any(), any())).thenReturn(new Accepted(completion));
        doThrow(raw).when(positions).attach(any(), same(completion));
        SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(positions, dispatcher);
        HandoffFailure failure = assertThrows(HandoffFailure.class,
            () -> submission.submit(reservation(), CloseReason.SHUTDOWN, () -> null));
        assertSame(raw, failure.getCause());
        assertSame(completion, failure.completion());
        assertSame(positions.snapshot().getFirst(), failure.entry());
        assertFalse(failure.toString().contains(raw.getMessage()));
        verify(positions, never()).rejected(any());
        verifyNoInteractions(completion, diagnostics);
    }

    @Test
    void fatalHandoffKeepsTheFatalFailureAndAddsTheAcceptedHandleAsSuppressed() {
        SshTerminalCleanupResults positions = spy(results);
        SshTerminalCleanupDispatcher dispatcher = mock(SshTerminalCleanupDispatcher.class);
        Completion completion = mock(Completion.class);
        AssertionError raw = new AssertionError("Synthetic fatal handoff failure");
        when(dispatcher.submit(any(), any())).thenReturn(new Accepted(completion));
        doThrow(raw).when(positions).attach(any(), same(completion));
        SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(positions, dispatcher);
        assertSame(raw, assertThrows(AssertionError.class,
            () -> submission.submit(reservation(), CloseReason.SHUTDOWN, () -> null)));
        assertEquals(1, raw.getSuppressed().length);
        HandoffFailure preserved = assertInstanceOf(HandoffFailure.class, raw.getSuppressed()[0]);
        assertSame(completion, preserved.completion());
        assertSame(positions.snapshot().getFirst(), preserved.entry());
        verify(positions, never()).rejected(any());
        verifyNoInteractions(completion, diagnostics);
    }

    @Test
    void realVirtualWorkerFinishesBeforeTheResultPositionIsReleased() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(
                results, context.getBean(SshTerminalCleanupDispatcher.class));
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Thread caller = Thread.currentThread();
            Reservation reservation = reservation();
            assertTrue(submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, () -> {
                assertNotSame(caller, Thread.currentThread());
                assertTrue(Thread.currentThread().isVirtual());
                assertFalse(Thread.holdsLock(results));
                assertFalse(Thread.holdsLock(context.getBean(SshTerminalCleanupTasks.class)));
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return null;
            }));
            Entry entry = results.snapshot().getFirst();
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertTrue(results.collect(entry).isEmpty());
                assertFalse(submission.submit(reservation, CloseReason.SHUTDOWN, () -> null));
            } finally {
                release.countDown();
            }
            await().atMost(3, TimeUnit.SECONDS)
                .until(() -> context.getBean(SshTerminalCleanupTasks.class).size() == 0);
            assertEquals(1, results.size());
            assertFalse(submission.submit(reservation(), CloseReason.SHUTDOWN, () -> null));
            assertSame(Succeeded.INSTANCE, collect(results, entry).outcome());
            assertEquals(0, results.size());
            assertTrue(results.collect(entry).isEmpty());
            verifyNoInteractions(diagnostics);
        });
    }

    @Test
    void acceptedCleanupFailureIsObservedAndDiagnosedOnce() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(
                results, context.getBean(SshTerminalCleanupDispatcher.class));
            Reservation reservation = reservation();
            IOException raw = new IOException("Synthetic cleanup failure");
            IOException related = new IOException("Synthetic related cleanup failure");
            raw.addSuppressed(related);
            UUID errorId = UUID.randomUUID();
            when(diagnostics.recordAndGenerateErrorId(raw, reservation, CloseReason.SHUTDOWN)).thenReturn(errorId);
            assertTrue(submission.submit(reservation, CloseReason.SHUTDOWN, () -> {
                throw raw;
            }));
            Entry entry = results.snapshot().getFirst();
            assertEquals(new Failed(errorId), collect(results, entry).outcome());
            assertArrayEquals(new Throwable[]{related}, raw.getSuppressed());
            assertEquals(0, results.size());
            assertTrue(results.collect(entry).isEmpty());
            verify(diagnostics).recordAndGenerateErrorId(raw, reservation, CloseReason.SHUTDOWN);
            verifyNoMoreInteractions(diagnostics);
        });
    }

    @Test
    void realExecutorRejectionReleasesPositionsAndAllowsExplicitSubmissionAfterRecovery() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            ThreadPoolTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(
                results, context.getBean(SshTerminalCleanupDispatcher.class));
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger calls = new AtomicInteger();
            Future<Void> occupying = executor.submit(() -> {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return null;
            });
            Reservation reservation = reservation();
            Callable<Void> cleanup = () -> {
                calls.incrementAndGet();
                return null;
            };
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(RejectedExecutionException.class,
                    () -> submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, cleanup));
                assertEquals(0, results.size());
                assertEquals(0, context.getBean(SshTerminalCleanupTasks.class).size());
                assertEquals(0, calls.get());
            } finally {
                release.countDown();
            }
            occupying.get(3, TimeUnit.SECONDS);
            await().atMost(3, TimeUnit.SECONDS).until(() -> executor.getActiveCount() == 0);
            assertTrue(submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, cleanup));
            assertSame(Succeeded.INSTANCE, collect(results, results.snapshot().getFirst()).outcome());
            assertEquals(1, calls.get());
            verifyNoInteractions(diagnostics);
        });
    }

    @Test
    void concurrentSubmissionsForOneOperationExecuteOnlyOnce() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(
                results, context.getBean(SshTerminalCleanupDispatcher.class));
            Reservation reservation = reservation();
            CountDownLatch ready = new CountDownLatch(12);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger calls = new AtomicInteger();
            Callable<Void> cleanup = () -> {
                calls.incrementAndGet();
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return null;
            };
            try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<Boolean>> attempts = new ArrayList<>();
                for (int index = 0; index < 12; index++) {
                    attempts.add(callers.submit(() -> {
                        ready.countDown();
                        assertTrue(start.await(3, TimeUnit.SECONDS));
                        return submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, cleanup);
                    }));
                }
                try {
                    assertTrue(ready.await(3, TimeUnit.SECONDS));
                    start.countDown();
                    int accepted = 0;
                    for (Future<Boolean> attempt : attempts) {
                        if (attempt.get(3, TimeUnit.SECONDS)) {
                            accepted++;
                        }
                    }
                    assertEquals(1, accepted);
                    assertTrue(entered.await(3, TimeUnit.SECONDS));
                    assertEquals(1, calls.get());
                    assertEquals(1, results.size());
                } finally {
                    start.countDown();
                    release.countDown();
                }
            }
            assertSame(Succeeded.INSTANCE, collect(results, results.snapshot().getFirst()).outcome());
            assertEquals(1, calls.get());
            verifyNoInteractions(diagnostics);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resourceRegistrationIsReleasedOnlyBySuccessfulStreamCleanup(boolean fail) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalStreamRegistry streams = new SshTerminalStreamRegistry(1);
            Reservation reservation = assertInstanceOf(Reservation.class,
                streams.reserve(UUID.randomUUID(), SshSessionId.newId()));
            Opened opened = new Opened(SshTerminalId.newId(), reservation.sessionId(), new SshTerminalSize(80, 24));
            streams.publishOpened(reservation, opened, 1);
            await().atMost(3, TimeUnit.SECONDS).until(() -> streams.findAttachTimeoutCandidates().contains(reservation));
            SshTerminalManagement terminals = mock(SshTerminalManagement.class);
            IllegalStateException raw = new IllegalStateException("Synthetic resource cleanup failure");
            UUID errorId = UUID.randomUUID();
            if (fail) {
                doThrow(raw).when(terminals).close(eq(reservation.callerSessionId()), eq(opened.terminalId()), any(Duration.class));
                when(diagnostics.recordAndGenerateErrorId(raw, reservation, CloseReason.ATTACH_TIMEOUT)).thenReturn(errorId);
            }
            SshTerminalStreamService service = new SshTerminalStreamService(streams, terminals);
            SshTerminalCleanupSubmission submission = new SshTerminalCleanupSubmission(
                results, context.getBean(SshTerminalCleanupDispatcher.class));
            assertTrue(submission.submit(reservation, CloseReason.ATTACH_TIMEOUT, () -> {
                service.close(reservation, CloseReason.ATTACH_TIMEOUT, Duration.ofSeconds(5));
                return null;
            }));
            Completed completed = collect(results, results.snapshot().getFirst());
            if (fail) {
                assertEquals(new Failed(errorId), completed.outcome());
                assertEquals(1, streams.size());
                assertSame(reservation, streams.findOwned(reservation.callerSessionId(), opened.terminalId()).orElseThrow());
                verify(diagnostics).recordAndGenerateErrorId(raw, reservation, CloseReason.ATTACH_TIMEOUT);
                verifyNoMoreInteractions(diagnostics);
            } else {
                assertSame(Succeeded.INSTANCE, completed.outcome());
                assertEquals(0, streams.size());
                verifyNoInteractions(diagnostics);
            }
            assertTrue(streams.findAttachTimeoutCandidates().isEmpty());
            assertEquals(0, results.size());
            assertEquals(0, context.getBean(SshTerminalCleanupTasks.class).size());
            verify(terminals).close(eq(reservation.callerSessionId()), eq(opened.terminalId()), any(Duration.class));
            verifyNoMoreInteractions(terminals);
        });
    }

    private SshTerminalCleanupSubmission submission(AsyncTaskExecutor executor) {
        return new SshTerminalCleanupSubmission(results, new SshTerminalCleanupDispatcher(tasks, executor));
    }

    private static Completed collect(SshTerminalCleanupResults results, Entry entry) {
        AtomicReference<Completed> completed = new AtomicReference<>();
        await().atMost(3, TimeUnit.SECONDS).until(() -> {
            Optional<Completed> observed = results.collect(entry);
            observed.ifPresent(completed::set);
            return observed.isPresent();
        });
        return completed.get();
    }

    private static Reservation reservation() {
        return new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId());
    }
}
