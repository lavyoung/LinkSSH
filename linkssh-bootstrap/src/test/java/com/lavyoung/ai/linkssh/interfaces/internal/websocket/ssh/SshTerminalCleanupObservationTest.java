package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Accepted;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Completion;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupObservation.Failed;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupObservation.Outcome;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupObservation.Succeeded;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证单次清理结果的诊断归属、并发发布、观察重试及实际提交组件联动。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalCleanupObservationTest {

    private final Reservation entry = new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId());
    private final Completion completion = mock(Completion.class);
    private final SshTerminalCleanupDiagnostics diagnostics = mock(SshTerminalCleanupDiagnostics.class);
    private final SshTerminalCleanupObservation observation =
        new SshTerminalCleanupObservation(entry, CloseReason.ATTACH_TIMEOUT, completion, diagnostics);

    @Test
    void invalidDependenciesAndMissingErrorIdAreRejected() {
        assertThrows(NullPointerException.class,
            () -> new SshTerminalCleanupObservation(null, CloseReason.SHUTDOWN, completion, diagnostics));
        assertThrows(NullPointerException.class,
            () -> new SshTerminalCleanupObservation(entry, null, completion, diagnostics));
        assertThrows(NullPointerException.class,
            () -> new SshTerminalCleanupObservation(entry, CloseReason.SHUTDOWN, null, diagnostics));
        assertThrows(NullPointerException.class,
            () -> new SshTerminalCleanupObservation(entry, CloseReason.SHUTDOWN, completion, null));
        assertThrows(NullPointerException.class, () -> new Failed(null));
        verifyNoInteractions(completion, diagnostics);
    }

    @Test
    void unfinishedTaskIsNeitherAwaitedNorDiagnosed() throws Exception {
        assertTrue(observation.poll().isEmpty());
        assertTrue(observation.poll().isEmpty());
        verify(completion, never()).await(anyLong());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void successfulResultIsCachedWithoutADiagnostic() throws Exception {
        when(completion.isDone()).thenReturn(true);
        assertSame(Succeeded.INSTANCE, observation.poll().orElseThrow());
        assertSame(Succeeded.INSTANCE, observation.poll().orElseThrow());
        verify(completion).await(0);
        verifyNoInteractions(diagnostics);
    }

    @Test
    void originalFailureIsDiagnosedOnceAndItsSafeResultIsReused() throws Exception {
        IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
        UUID errorId = failWith(raw);
        Outcome result = observation.poll().orElseThrow();
        assertEquals(new Failed(errorId), result);
        assertSame(result, observation.poll().orElseThrow());
        assertFalse(result.toString().contains("SYNTHETIC_"));
        verify(completion).await(0);
        verify(diagnostics).recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT);
        verifyNoMoreInteractions(diagnostics);
    }

    @Test
    void missingExecutionCauseFallsBackToThePreservedWrapper() throws Exception {
        when(completion.isDone()).thenReturn(true);
        ExecutionException wrapper = new ExecutionException((Throwable) null);
        doThrow(wrapper).when(completion).await(0);
        UUID errorId = UUID.randomUUID();
        when(diagnostics.recordAndGenerateErrorId(wrapper, entry, CloseReason.ATTACH_TIMEOUT)).thenReturn(errorId);
        assertEquals(new Failed(errorId), observation.poll().orElseThrow());
        verify(diagnostics).recordAndGenerateErrorId(wrapper, entry, CloseReason.ATTACH_TIMEOUT);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void observerTimeoutOrInterruptionAllowsAnotherObservationWithoutDiagnosingCleanup(boolean interrupt)
        throws Exception {
        when(completion.isDone()).thenReturn(true);
        Exception observerFailure = interrupt ? new InterruptedException("Synthetic observer interruption")
            : new TimeoutException("Synthetic result not ready");
        doThrow(observerFailure).doNothing().when(completion).await(0);
        try {
            assertTrue(observation.poll().isEmpty());
            assertEquals(interrupt, Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertSame(Succeeded.INSTANCE, observation.poll().orElseThrow());
        verify(completion, times(2)).await(0);
        verifyNoInteractions(diagnostics);
    }

    @Test
    void unexpectedCancellationIsPreservedAndNeverCachedAsACompletedCleanup() throws Exception {
        when(completion.isDone()).thenReturn(true);
        CancellationException raw = new CancellationException("Synthetic unexpected cancellation");
        doThrow(raw).when(completion).await(0);
        assertSame(raw, assertThrows(CancellationException.class, observation::poll));
        assertSame(raw, assertThrows(CancellationException.class, observation::poll));
        verify(completion, times(2)).await(0);
        verifyNoInteractions(diagnostics);
    }

    @Test
    void diagnosticFailureDoesNotPublishAFakeResultOrLockOutTheNextObserver() throws Exception {
        IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
        when(completion.isDone()).thenReturn(true);
        doThrow(new ExecutionException(raw)).when(completion).await(0);
        IllegalStateException diagnosticFailure = new IllegalStateException("Synthetic diagnostic failure");
        UUID errorId = UUID.randomUUID();
        when(diagnostics.recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT))
            .thenThrow(diagnosticFailure).thenReturn(errorId);
        assertSame(diagnosticFailure, assertThrows(IllegalStateException.class, observation::poll));
        assertEquals(new Failed(errorId), observation.poll().orElseThrow());
    }

    @Test
    void concurrentObserversShareOneDiagnosisAndOnePublishedResult() throws Exception {
        IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
        UUID errorId = failWith(raw);
        List<Future<Outcome>> results = new ArrayList<>();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                results.add(workers.submit(() -> completed(observation)));
            }
            Outcome first = results.getFirst().get(5, TimeUnit.SECONDS);
            assertEquals(new Failed(errorId), first);
            for (Future<Outcome> result : results) {
                assertSame(first, result.get(5, TimeUnit.SECONDS));
            }
        }
        verify(completion).await(0);
        verify(diagnostics).recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT);
    }

    @Test
    void anotherObserverReturnsEmptyWhileTheOwnerIsRecordingTheFailure() throws Exception {
        IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
        when(completion.isDone()).thenReturn(true);
        doThrow(new ExecutionException(raw)).when(completion).await(0);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        UUID errorId = UUID.randomUUID();
        when(diagnostics.recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT)).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return errorId;
        });
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Optional<Outcome>> owner = workers.submit(observation::poll);
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertTrue(observation.poll().isEmpty());
            } finally {
                release.countDown();
            }
            Outcome result = owner.get(3, TimeUnit.SECONDS).orElseThrow();
            assertEquals(new Failed(errorId), result);
            assertSame(result, observation.poll().orElseThrow());
        } finally {
            release.countDown();
        }
        verify(diagnostics).recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT);
    }

    @Test
    void realSubmissionKeepsThePendingResultAndObservesItsOriginalFailure() {
        new ApplicationContextRunner().withUserConfiguration(SshTerminalTaskConfiguration.class, SshTerminalCleanupDiagnostics.class)
            .withPropertyValues("spring.profiles.active=desktop-local", "linkssh.ssh.terminal.max-terminals=1")
            .run(context -> {
                assertThat(context).hasNotFailed();
                SshTerminalCleanupDispatcher dispatcher = context.getBean(SshTerminalCleanupDispatcher.class);
                SshTerminalCleanupTasks tasks = context.getBean(SshTerminalCleanupTasks.class);
                IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
                UUID errorId = UUID.randomUUID();
                when(diagnostics.recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT)).thenReturn(errorId);
                CountDownLatch entered = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                Accepted accepted = assertInstanceOf(Accepted.class, dispatcher.submit(entry, () -> {
                    entered.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    throw raw;
                }));
                SshTerminalCleanupObservation actual = new SshTerminalCleanupObservation(
                    entry, CloseReason.ATTACH_TIMEOUT, accepted.completion(), diagnostics);
                try {
                    assertTrue(entered.await(3, TimeUnit.SECONDS));
                    assertTrue(actual.poll().isEmpty());
                    assertEquals(1, tasks.size());
                    verifyNoInteractions(diagnostics);
                } finally {
                    release.countDown();
                }
                assertEquals(new Failed(errorId), completed(actual));
                assertEquals(0, tasks.size());
                verify(diagnostics).recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT);
            });
    }

    private UUID failWith(Throwable raw) throws Exception {
        when(completion.isDone()).thenReturn(true);
        doThrow(new ExecutionException(raw)).when(completion).await(0);
        UUID errorId = UUID.randomUUID();
        when(diagnostics.recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT)).thenReturn(errorId);
        return errorId;
    }

    private static Outcome completed(SshTerminalCleanupObservation observation) {
        await().atMost(3, TimeUnit.SECONDS).until(() -> observation.poll().isPresent());
        return observation.poll().orElseThrow();
    }
}
