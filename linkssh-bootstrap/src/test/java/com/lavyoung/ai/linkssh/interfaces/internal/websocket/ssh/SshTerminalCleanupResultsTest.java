package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Completion;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupObservation.Failed;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupObservation.Succeeded;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupResults.Completed;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupResults.Entry;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.CloseHandle;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证清理结果的有界占位、唯一绑定、锁外诊断和并发单次消费。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalCleanupResultsTest {

    private final SshTerminalCleanupDiagnostics diagnostics = mock(SshTerminalCleanupDiagnostics.class);
    private final SshTerminalCleanupResults results = new SshTerminalCleanupResults(1, diagnostics);
    private final Reservation reservation = reservation();
    private final Completion completion = mock(Completion.class);

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void invalidCapacityIsRejected(int capacity) {
        assertThrows(IllegalArgumentException.class, () -> new SshTerminalCleanupResults(capacity, diagnostics));
    }

    @Test
    void missingDependenciesAndArgumentsDoNotChangeRegistration() {
        assertThrows(NullPointerException.class, () -> new SshTerminalCleanupResults(1, null));
        assertThrows(NullPointerException.class, () -> results.reserve(null, CloseReason.SHUTDOWN));
        assertThrows(NullPointerException.class, () -> results.reserve(reservation, null));
        assertThrows(NullPointerException.class, () -> results.attach(null, completion));
        assertThrows(NullPointerException.class, () -> results.attach(null, null));
        assertThrows(NullPointerException.class, () -> results.rejected(null));
        assertThrows(NullPointerException.class, () -> results.collect(null));
        assertThrows(NullPointerException.class, () -> new Completed(null, CloseReason.SHUTDOWN, Succeeded.INSTANCE));
        assertThrows(NullPointerException.class, () -> new Completed(reservation, null, Succeeded.INSTANCE));
        assertThrows(NullPointerException.class, () -> new Completed(reservation, CloseReason.SHUTDOWN, null));
        assertEquals(0, results.size());
        verifyNoInteractions(completion, diagnostics);
    }

    @Test
    void pendingPositionAlreadyConsumesCapacityAndKeepsAnImmutableSnapshot() {
        Entry entry = reserve();
        assertSame(reservation, entry.reservation());
        assertSame(CloseReason.ATTACH_TIMEOUT, entry.reason());
        assertTrue(results.reserve(reservation, CloseReason.SHUTDOWN).isEmpty());
        assertTrue(results.reserve(reservation(), CloseReason.ATTACH_TIMEOUT).isEmpty());
        assertTrue(results.collect(entry).isEmpty());
        List<Entry> snapshot = results.snapshot();
        assertSame(entry, snapshot.getFirst());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertEquals(1, results.size());
        assertTrue(results.rejected(entry));
        assertFalse(results.rejected(entry));
        assertEquals(0, results.size());
        assertSame(entry, snapshot.getFirst());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void staleAndForeignPositionsCannotBindOrReleaseTheCurrentRegistration() {
        Entry old = reserve();
        assertTrue(results.rejected(old));
        Entry current = reserve();
        SshTerminalCleanupResults other = new SshTerminalCleanupResults(1, diagnostics);
        Entry foreign = other.reserve(reservation, CloseReason.SHUTDOWN).orElseThrow();
        assertFalse(results.attach(old, completion));
        assertFalse(results.attach(foreign, completion));
        assertFalse(results.rejected(old));
        assertFalse(results.rejected(foreign));
        assertTrue(results.collect(old).isEmpty());
        assertTrue(results.collect(foreign).isEmpty());
        assertEquals(1, results.size());
        assertTrue(results.attach(current, completion));
        assertFalse(results.attach(current, completion));
        assertFalse(results.rejected(current));
        assertTrue(results.collect(current).isEmpty());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void finishedButUnconsumedTaskKeepsCapacityAndIsDeliveredOnlyOnce() throws Exception {
        Entry entry = reserve();
        when(completion.isDone()).thenReturn(true);
        assertTrue(results.attach(entry, completion));
        assertEquals(1, results.size());
        assertTrue(results.reserve(reservation(), CloseReason.SHUTDOWN).isEmpty());
        verify(completion, never()).await(anyLong());
        Completed completed = results.collect(entry).orElseThrow();
        assertSame(reservation, completed.reservation());
        assertSame(CloseReason.ATTACH_TIMEOUT, completed.reason());
        assertSame(Succeeded.INSTANCE, completed.outcome());
        assertEquals(0, results.size());
        assertTrue(results.collect(entry).isEmpty());
        assertFalse(results.rejected(entry));
        assertEquals("TerminalCleanupResultEntry[redacted]", entry.toString());
        assertEquals("TerminalCleanupResult[redacted]", completed.toString());
        verify(completion).await(0);
        verifyNoInteractions(diagnostics);
    }

    @Test
    void failureIsDiagnosedOutsideTheRegistryLockBeforeThePositionIsConsumed() throws Exception {
        Entry entry = reserve();
        IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
        UUID errorId = failWith(raw);
        when(diagnostics.recordAndGenerateErrorId(raw, reservation, CloseReason.ATTACH_TIMEOUT)).thenAnswer(call -> {
            assertFalse(Thread.holdsLock(results));
            assertEquals(1, results.size());
            assertTrue(results.reserve(reservation(), CloseReason.SHUTDOWN).isEmpty());
            return errorId;
        });
        assertTrue(results.attach(entry, completion));
        Completed completed = results.collect(entry).orElseThrow();
        assertEquals(new Failed(errorId), completed.outcome());
        assertFalse(completed.toString().contains("SYNTHETIC_"));
        assertEquals(0, results.size());
        verify(diagnostics).recordAndGenerateErrorId(raw, reservation, CloseReason.ATTACH_TIMEOUT);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void incompleteObservationRetainsThePositionForTheNextAttempt(boolean interrupt) throws Exception {
        Entry entry = reserve();
        when(completion.isDone()).thenReturn(true);
        Exception pending = interrupt ? new InterruptedException("Synthetic observation interruption")
            : new TimeoutException("Synthetic not ready");
        doThrow(pending).doNothing().when(completion).await(0);
        assertTrue(results.attach(entry, completion));
        try {
            assertTrue(results.collect(entry).isEmpty());
            assertEquals(interrupt, Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(1, results.size());
        assertSame(Succeeded.INSTANCE, results.collect(entry).orElseThrow().outcome());
        assertEquals(0, results.size());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void cancelledFutureDoesNotReleaseTheResultPosition() throws Exception {
        Entry entry = reserve();
        when(completion.isDone()).thenReturn(true);
        CancellationException raw = new CancellationException("Synthetic unexpected cancellation");
        doThrow(raw).when(completion).await(0);
        assertTrue(results.attach(entry, completion));
        assertSame(raw, assertThrows(CancellationException.class, () -> results.collect(entry)));
        assertEquals(1, results.size());
        assertFalse(results.rejected(entry));
        verifyNoInteractions(diagnostics);
    }

    @Test
    void diagnosticFailureKeepsTheResultAndAllowsASubsequentObservation() throws Exception {
        Entry entry = reserve();
        IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
        UUID errorId = failWith(raw);
        IllegalStateException unavailable = new IllegalStateException("Synthetic diagnostic unavailable");
        when(diagnostics.recordAndGenerateErrorId(raw, reservation, CloseReason.ATTACH_TIMEOUT))
            .thenThrow(unavailable).thenReturn(errorId);
        assertTrue(results.attach(entry, completion));
        assertSame(unavailable, assertThrows(IllegalStateException.class, () -> results.collect(entry)));
        assertEquals(1, results.size());
        assertEquals(new Failed(errorId), results.collect(entry).orElseThrow().outcome());
        assertEquals(0, results.size());
    }

    @Test
    void concurrentCollectorsDeliverOneResultAndRecordOneDiagnostic() throws Exception {
        Entry entry = reserve();
        IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
        UUID errorId = failWith(raw);
        assertTrue(results.attach(entry, completion));
        List<Future<Optional<Completed>>> attempts = new ArrayList<>();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                attempts.add(workers.submit(() -> results.collect(entry)));
            }
            List<Completed> collected = new ArrayList<>();
            for (Future<Optional<Completed>> attempt : attempts) {
                attempt.get(5, TimeUnit.SECONDS).ifPresent(collected::add);
            }
            assertEquals(1, collected.size());
            assertEquals(new Failed(errorId), collected.getFirst().outcome());
        }
        assertEquals(0, results.size());
        verify(completion).await(0);
        verify(diagnostics).recordAndGenerateErrorId(raw, reservation, CloseReason.ATTACH_TIMEOUT);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentReservationsHonorDuplicateAndCapacityLimits(boolean sameOperation) throws Exception {
        SshTerminalCleanupResults bounded = new SshTerminalCleanupResults(4, diagnostics);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Optional<Entry>>> attempts = new ArrayList<>();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                Reservation candidate = sameOperation ? reservation : reservation();
                attempts.add(workers.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return bounded.reserve(candidate, CloseReason.ATTACH_TIMEOUT);
                }));
            }
            start.countDown();
            List<Entry> granted = new ArrayList<>();
            for (Future<Optional<Entry>> attempt : attempts) {
                attempt.get(5, TimeUnit.SECONDS).ifPresent(granted::add);
            }
            assertEquals(sameOperation ? 1 : 4, granted.size());
            assertEquals(granted.size(), bounded.size());
            for (Entry entry : granted) {
                assertTrue(bounded.rejected(entry));
            }
            assertEquals(0, bounded.size());
        } finally {
            start.countDown();
        }
    }

    @Test
    void consumingAFailedResultDoesNotReleaseTheFlowResourceRegistration() throws Exception {
        SshTerminalStreamRegistry streams = new SshTerminalStreamRegistry(1);
        Reservation flow = assertInstanceOf(Reservation.class,
            streams.reserve(reservation.callerSessionId(), reservation.sessionId()));
        Opened opened = new Opened(SshTerminalId.newId(), flow.sessionId(), new SshTerminalSize(80, 24));
        streams.publishOpened(flow, opened, Long.MAX_VALUE);
        CloseHandle owner = streams.beginClose(flow, CloseReason.EXPLICIT).orElseThrow();
        IOException raw = new IOException("SYNTHETIC_PRIVATE_MARKER");
        assertTrue(streams.failClose(owner, raw));
        Entry entry = results.reserve(flow, CloseReason.EXPLICIT).orElseThrow();
        when(completion.isDone()).thenReturn(true);
        doThrow(new ExecutionException(raw)).when(completion).await(0);
        UUID errorId = UUID.randomUUID();
        when(diagnostics.recordAndGenerateErrorId(raw, flow, CloseReason.EXPLICIT)).thenReturn(errorId);
        assertTrue(results.attach(entry, completion));
        assertEquals(new Failed(errorId), results.collect(entry).orElseThrow().outcome());
        assertEquals(0, results.size());
        assertEquals(1, streams.size());
        assertSame(flow, streams.findOwned(flow.callerSessionId(), opened.terminalId()).orElseThrow());
    }

    private Entry reserve() {
        return results.reserve(reservation, CloseReason.ATTACH_TIMEOUT).orElseThrow();
    }

    private UUID failWith(Throwable raw) throws Exception {
        when(completion.isDone()).thenReturn(true);
        doThrow(new ExecutionException(raw)).when(completion).await(0);
        UUID errorId = UUID.randomUUID();
        when(diagnostics.recordAndGenerateErrorId(raw, reservation, CloseReason.ATTACH_TIMEOUT)).thenReturn(errorId);
        return errorId;
    }

    private static Reservation reservation() {
        return new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId());
    }
}
