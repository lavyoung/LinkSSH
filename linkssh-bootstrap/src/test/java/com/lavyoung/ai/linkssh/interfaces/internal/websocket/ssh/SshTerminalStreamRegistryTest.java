package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseAttempt;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseWaiter;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.socket.WebSocketSession;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端流的预留、双索引发布、打开补偿、调用者隔离、关闭执行权与停止协调，不打开真实 SSH 通道。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamRegistryTest {
    private final WebSocketSession socket = org.mockito.Mockito.mock(WebSocketSession.class);

    private static final long ATTACH_NANOS = TimeUnit.SECONDS.toNanos(10);

    private final UUID caller = UUID.randomUUID();

    @Test
    void rejectsInvalidArgumentsWithoutConsumingCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new SshTerminalStreamRegistry(0));
        assertThrows(IllegalArgumentException.class, () -> new SshTerminalStreamRegistry(-1));
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        assertThrows(NullPointerException.class, () -> registry.reserve(null, SshSessionId.newId()));
        assertThrows(NullPointerException.class, () -> registry.reserve(caller, null));
        assertThrows(NullPointerException.class, () -> registry.release(null));
        assertEquals(0, registry.size());
        assertTrue(registry.release(reserve(registry)));
    }

    @Test
    void onlyOriginalReservationCanReleaseItsSlotOnce() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        SshSessionId parent = SshSessionId.newId();
        Reservation first = assertInstanceOf(Reservation.class, registry.reserve(caller, parent));
        Reservation copy = new Reservation(first.operationId(), caller, parent);
        assertEquals(first, copy);
        assertFalse(registry.release(copy));
        assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, SshSessionId.newId()));
        assertTrue(registry.release(first));
        Reservation next = assertInstanceOf(Reservation.class, registry.reserve(caller, parent));
        assertNotEquals(first.operationId(), next.operationId());
        assertFalse(registry.release(first));
        assertEquals(1, registry.size());
        assertTrue(registry.release(next));
        assertFalse(registry.release(next));
        assertEquals(0, registry.size());
    }

    @Test
    void publicationPreservesOneSlotAndOnlyTheOwnerCanFindIt() throws InterruptedException {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));

        UUID sameCaller = UUID.fromString(caller.toString());
        SshTerminalId sameTerminal = new SshTerminalId(opened.terminalId().value());
        assertSame(entry, registry.findOwned(sameCaller, sameTerminal).orElseThrow());
        assertTrue(registry.findOwned(UUID.randomUUID(), sameTerminal).isEmpty());
        assertTrue(registry.findOwned(caller, SshTerminalId.newId()).isEmpty());
        assertFalse(registry.release(entry));
        assertEquals(1, registry.size());
        assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, SshSessionId.newId()));
        assertSame(entry, registry.beginShutdown().getFirst());
        assertFalse(registry.awaitEmpty(0));
    }

    @Test
    void invalidPublicationLeavesReservationUsableAndNoTerminalIndexed() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened valid = openedFor(entry);
        Opened foreign = new Opened(SshTerminalId.newId(), SshSessionId.newId(), valid.size());
        assertThrows(NullPointerException.class, () -> registry.publishOpened(null, valid, ATTACH_NANOS));
        assertThrows(NullPointerException.class, () -> registry.publishOpened(entry, null, ATTACH_NANOS));
        assertThrows(NullPointerException.class, () -> registry.findOwned(null, valid.terminalId()));
        assertThrows(NullPointerException.class, () -> registry.findOwned(caller, null));
        assertThrows(IllegalArgumentException.class, () -> registry.publishOpened(entry, foreign, ATTACH_NANOS));
        assertThrows(IllegalArgumentException.class, () -> registry.publishOpened(entry, valid, 0));
        assertTrue(registry.findOwned(caller, foreign.terminalId()).isEmpty());
        assertTrue(registry.findOwned(caller, valid.terminalId()).isEmpty());
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, valid, ATTACH_NANOS));
    }

    @Test
    void copiedOrReleasedReservationCannotPublishLateResult() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Reservation copy = new Reservation(entry.operationId(), caller, entry.sessionId());
        Opened opened = openedFor(entry);
        assertEquals(Publication.STALE_RESERVATION, registry.publishOpened(copy, opened, ATTACH_NANOS));
        assertTrue(registry.release(entry));
        Reservation next = assertInstanceOf(Reservation.class, registry.reserve(caller, entry.sessionId()));
        assertEquals(Publication.STALE_RESERVATION, registry.publishOpened(entry, opened, ATTACH_NANOS));
        assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
        assertTrue(registry.release(next));
    }

    @Test
    void duplicateTerminalCannotChangeOwnerAndOneOperationCannotPublishTwice() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation first = reserve(registry);
        UUID otherCaller = UUID.randomUUID();
        Reservation second = assertInstanceOf(Reservation.class, registry.reserve(otherCaller, SshSessionId.newId()));
        Opened original = openedFor(first);
        Opened conflict = new Opened(original.terminalId(), second.sessionId(), original.size());
        Opened replacement = openedFor(first);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(first, original, ATTACH_NANOS));
        assertEquals(Publication.ALREADY_INDEXED, registry.publishOpened(second, conflict, ATTACH_NANOS));
        assertEquals(Publication.STALE_RESERVATION, registry.publishOpened(first, replacement, ATTACH_NANOS));
        assertSame(first, registry.findOwned(caller, original.terminalId()).orElseThrow());
        assertTrue(registry.findOwned(otherCaller, original.terminalId()).isEmpty());
        assertTrue(registry.findOwned(caller, replacement.terminalId()).isEmpty());
        assertTrue(registry.release(second));
        assertEquals(1, registry.size());
    }

    @Test
    void shutdownRejectsLatePublicationButRecognizesAnAlreadyPublishedTerminal() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation published = reserve(registry);
        Reservation pending = reserve(registry);
        Opened first = openedFor(published);
        Opened late = openedFor(pending);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(published, first, ATTACH_NANOS));
        assertEquals(Set.of(published, pending), Set.copyOf(registry.beginShutdown()));
        assertEquals(Publication.ALREADY_INDEXED, registry.publishOpened(published, first, ATTACH_NANOS));
        assertEquals(Publication.STOPPING, registry.publishOpened(pending, late, ATTACH_NANOS));
        assertTrue(registry.findOwned(caller, late.terminalId()).isEmpty());
        assertSame(published, registry.findOwned(caller, first.terminalId()).orElseThrow());
        assertEquals(2, registry.size());
        CloseHandle compensation = registry.beginOpenCompensation(pending, late).orElseThrow();
        assertFalse(registry.release(pending));
        assertTrue(registry.completeClose(compensation));
        assertEquals(1, registry.size());
        assertFalse(registry.release(published));
    }

    @Test
    void compensationRequiresTheOriginalOpeningAndMatchingParent() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation stale = reserve(registry);
        assertTrue(registry.release(stale));
        Reservation entry = assertInstanceOf(Reservation.class, registry.reserve(caller, stale.sessionId()));
        Reservation copy = new Reservation(entry.operationId(), caller, entry.sessionId());
        Opened opened = openedFor(entry);
        Opened foreign = new Opened(opened.terminalId(), SshSessionId.newId(), opened.size());
        assertThrows(NullPointerException.class, () -> registry.beginOpenCompensation(null, opened));
        assertThrows(NullPointerException.class, () -> registry.beginOpenCompensation(entry, null));
        assertTrue(registry.beginOpenCompensation(stale, opened).isEmpty());
        assertTrue(registry.beginOpenCompensation(copy, opened).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> registry.beginOpenCompensation(entry, foreign));
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));
        assertTrue(registry.beginOpenCompensation(entry, openedFor(entry)).isEmpty());
        assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertEquals(1, registry.size());
    }

    @Test
    void cleanupOnlyRegistrationIsInvisibleToClientsButStillConsumesOneSlot() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        CloseHandle handle = registry.beginOpenCompensation(entry, opened).orElseThrow();
        assertSame(entry, handle.reservation());
        assertEquals(opened.terminalId(), handle.terminalId());
        assertEquals(CloseReason.OPEN_COMPENSATION, assertInstanceOf(CloseAttempt.class, handle.decision()).reason());
        assertTrue(registry.beginOpenCompensation(entry, opened).isEmpty());
        assertTrue(registry.beginOpenCompensation(entry, openedFor(entry)).isEmpty());
        assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
        assertTrue(registry.beginClose(caller, opened.terminalId()).isEmpty());
        assertTrue(registry.beginClose(entry, CloseReason.SHUTDOWN).isEmpty());
        assertTrue(registry.beginClose(entry, CloseReason.ATTACH_TIMEOUT).isEmpty());
        assertEquals(1, registry.size());
        assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, entry.sessionId()));
        assertFalse(registry.release(entry));
        assertTrue(registry.completeClose(handle));
        assertEquals(0, registry.size());
        assertTrue(registry.release(reserve(registry)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void indexedTerminalRejectsConflictingCompensationAndPublicationUntilRemoved(boolean cleanupOnly) {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation first = reserve(registry);
        Reservation second = assertInstanceOf(Reservation.class, registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
        Opened original = openedFor(first);
        Opened conflict = new Opened(original.terminalId(), second.sessionId(), original.size());
        CloseHandle owner;
        if (cleanupOnly) {
            owner = registry.beginOpenCompensation(first, original).orElseThrow();
        } else {
            assertEquals(Publication.PUBLISHED, registry.publishOpened(first, original, ATTACH_NANOS));
            assertTrue(registry.beginOpenCompensation(second, conflict).isEmpty());
            assertSame(first, registry.findOwned(caller, original.terminalId()).orElseThrow());
            owner = registry.beginClose(caller, original.terminalId()).orElseThrow();
        }
        assertTrue(registry.beginOpenCompensation(second, conflict).isEmpty());
        assertEquals(Publication.ALREADY_INDEXED, registry.publishOpened(second, conflict, ATTACH_NANOS));
        assertTrue(registry.findOwned(second.callerSessionId(), original.terminalId()).isEmpty());
        assertEquals(2, registry.size());
        assertTrue(registry.completeClose(owner));
        assertEquals(Publication.PUBLISHED, registry.publishOpened(second, conflict, ATTACH_NANOS));
        assertFalse(registry.completeClose(owner));
        assertTrue(registry.beginOpenCompensation(first, original).isEmpty());
        assertSame(second, registry.findOwned(second.callerSessionId(), conflict.terminalId()).orElseThrow());
    }

    @Test
    void lateTerminalSurvivesFailedCompensationAndOnlyShutdownCanRetryIt() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened late = openedFor(entry);
        assertSame(entry, registry.beginShutdown().getFirst());
        assertEquals(Publication.STOPPING, registry.publishOpened(entry, late, ATTACH_NANOS));
        CloseHandle first = registry.beginOpenCompensation(entry, late).orElseThrow();
        CloseWaiter waiter = assertInstanceOf(CloseWaiter.class,
            registry.beginClose(entry, CloseReason.SHUTDOWN).orElseThrow().decision());
        IllegalStateException failure = new IllegalStateException("Compensation failed");
        assertTrue(registry.failClose(first, failure));
        assertFalse(registry.awaitEmpty(0));
        assertFalse(registry.release(entry));
        assertTrue(registry.findOwned(caller, late.terminalId()).isEmpty());
        assertTrue(registry.beginClose(caller, late.terminalId()).isEmpty());
        assertTrue(registry.beginClose(entry, CloseReason.EXPLICIT).isEmpty());
        assertTrue(registry.beginOpenCompensation(entry, late).isEmpty());
        assertEquals(Publication.ALREADY_INDEXED, registry.publishOpened(entry, late, ATTACH_NANOS));
        Reservation retained = registry.beginShutdown().getFirst();
        assertSame(entry, retained);
        CloseHandle retry = registry.beginClose(retained, CloseReason.SHUTDOWN).orElseThrow();
        assertEquals(CloseReason.SHUTDOWN, assertInstanceOf(CloseAttempt.class, retry.decision()).reason());
        assertEquals(late.terminalId(), retry.terminalId());
        assertFalse(registry.completeClose(first));
        assertEquals(1, registry.size());
        assertTrue(registry.completeClose(retry));
        assertTrue(registry.awaitEmpty(0));
        assertSame(failure, assertThrows(ExecutionException.class, () -> waiter.await(0)).getCause());
    }

    @Test
    void publicationAndCompensationCannotBothClaimTheSameOpening() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Publication> publishing = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return registry.publishOpened(entry, opened, ATTACH_NANOS);
            });
            start.await(5, TimeUnit.SECONDS);
            Optional<CloseHandle> compensation = registry.beginOpenCompensation(entry, opened);
            Publication result = publishing.get(5, TimeUnit.SECONDS);
            assertEquals(1, registry.size());
            assertFalse(registry.release(entry));
            if (result == Publication.PUBLISHED) {
                assertTrue(compensation.isEmpty());
                assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
                assertTrue(registry.completeClose(registry.beginClose(caller, opened.terminalId()).orElseThrow()));
            } else {
                assertEquals(Publication.ALREADY_INDEXED, result);
                assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
                assertTrue(registry.completeClose(compensation.orElseThrow()));
            }
        }
        assertEquals(0, registry.size());
    }

    @Test
    void invalidOrForeignCloseRequestsCannotClaimTheOwnersAttempt() throws InterruptedException {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));

        assertThrows(NullPointerException.class, () -> registry.beginClose(null, opened.terminalId()));
        assertThrows(NullPointerException.class, () -> registry.beginClose(caller, null));
        assertThrows(NullPointerException.class, () -> registry.beginClose(null, CloseReason.EXPLICIT));
        assertThrows(NullPointerException.class, () -> registry.beginClose(entry, null));
        UUID stranger = UUID.randomUUID();
        assertTrue(registry.beginClose(stranger, opened.terminalId()).isEmpty());
        assertTrue(registry.beginClose(caller, SshTerminalId.newId()).isEmpty());

        CloseHandle handle = registry.beginClose(UUID.fromString(caller.toString()),
            new SshTerminalId(opened.terminalId().value())).orElseThrow();
        assertSame(entry, handle.reservation());
        assertEquals(opened.terminalId(), handle.terminalId());
        assertEquals(CloseReason.EXPLICIT, assertInstanceOf(CloseAttempt.class, handle.decision()).reason());
        assertEquals("TerminalStreamCloseHandle[redacted]", handle.toString());
        assertTrue(registry.beginClose(stranger, opened.terminalId()).isEmpty());
        assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertFalse(registry.release(entry));
        assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, entry.sessionId()));
        assertSame(entry, registry.beginShutdown().getFirst());
        assertFalse(registry.awaitEmpty(0));
    }

    @Test
    void unpublishedReleasedAndCopiedReservationsCannotCloseAnotherStream() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation stale = reserve(registry);
        assertTrue(registry.beginClose(stale, CloseReason.EXPLICIT).isEmpty());
        assertTrue(registry.release(stale));

        Reservation current = assertInstanceOf(Reservation.class, registry.reserve(caller, stale.sessionId()));
        Reservation copy = new Reservation(current.operationId(), caller, current.sessionId());
        Opened opened = openedFor(current);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(current, opened, ATTACH_NANOS));
        assertTrue(registry.beginClose(stale, CloseReason.EXPLICIT).isEmpty());
        assertTrue(registry.beginClose(copy, CloseReason.EXPLICIT).isEmpty());
        assertInstanceOf(CloseAttempt.class, registry.beginClose(current, CloseReason.EXPLICIT).orElseThrow().decision());
        assertTrue(registry.beginClose(copy, CloseReason.EXPLICIT).isEmpty());
    }

    @Test
    void shutdownCanClaimOnlyPublishedEntriesAfterAdmissionStops() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation published = reserve(registry);
        Reservation pending = reserve(registry);
        Opened opened = openedFor(published);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(published, opened, Long.MAX_VALUE));
        assertTrue(registry.beginClose(published, CloseReason.ATTACH_TIMEOUT).isEmpty());
        assertTrue(registry.beginClose(published, CloseReason.SHUTDOWN).isEmpty());

        registry.beginShutdown();
        assertTrue(registry.beginClose(pending, CloseReason.SHUTDOWN).isEmpty());
        assertTrue(registry.release(pending));
        CloseHandle handle = registry.beginClose(published, CloseReason.SHUTDOWN).orElseThrow();
        assertEquals(CloseReason.SHUTDOWN, assertInstanceOf(CloseAttempt.class, handle.decision()).reason());
        assertInstanceOf(CloseWaiter.class, registry.beginClose(caller, opened.terminalId()).orElseThrow().decision());
        assertEquals(1, registry.size());
    }

    @Test
    void expiredAttachAndExplicitCloseShareOnePendingResult() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, 1));
        // 等待单调时钟至少前进一个刻度，保证发布时的 1 ns 预算已经用尽。
        long published = System.nanoTime();
        while (System.nanoTime() == published) {
            Thread.onSpinWait();
        }
        CloseHandle handle = registry.beginClose(entry, CloseReason.ATTACH_TIMEOUT).orElseThrow();
        assertEquals(CloseReason.ATTACH_TIMEOUT, assertInstanceOf(CloseAttempt.class, handle.decision()).reason());
        CloseHandle repeated = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        CloseWaiter waiter = assertInstanceOf(CloseWaiter.class, repeated.decision());
        assertThrows(TimeoutException.class, () -> waiter.await(0));
        assertInstanceOf(CloseWaiter.class, registry.beginClose(entry, CloseReason.ATTACH_TIMEOUT).orElseThrow().decision());
        assertFalse(registry.release(entry));
    }

    @Test
    void terminalsOfOneParentHaveIndependentCloseAttemptsAndWaiters() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation first = reserve(registry);
        Reservation second = assertInstanceOf(Reservation.class, registry.reserve(caller, first.sessionId()));
        Opened left = openedFor(first);
        Opened right = openedFor(second);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(first, left, ATTACH_NANOS));
        assertEquals(Publication.PUBLISHED, registry.publishOpened(second, right, ATTACH_NANOS));

        CloseHandle firstHandle = registry.beginClose(caller, left.terminalId()).orElseThrow();
        CloseHandle secondHandle = registry.beginClose(caller, right.terminalId()).orElseThrow();
        CloseAttempt firstOwner = assertInstanceOf(CloseAttempt.class, firstHandle.decision());
        CloseAttempt secondOwner = assertInstanceOf(CloseAttempt.class, secondHandle.decision());
        assertNotSame(firstOwner, secondOwner);
        CloseWaiter firstWaiter = assertInstanceOf(CloseWaiter.class,
            registry.beginClose(first, CloseReason.EXPLICIT).orElseThrow().decision());
        CloseWaiter secondWaiter = assertInstanceOf(CloseWaiter.class,
            registry.beginClose(second, CloseReason.EXPLICIT).orElseThrow().decision());

        assertTrue(registry.completeClose(firstHandle));
        firstWaiter.await(0);
        assertTrue(registry.findOwned(caller, left.terminalId()).isEmpty());
        assertEquals(1, registry.size());
        assertThrows(TimeoutException.class, () -> secondWaiter.await(0));
        IllegalStateException failure = new IllegalStateException("Cleanup failed");
        assertTrue(registry.failClose(secondHandle, failure));
        assertSame(failure, assertThrows(ExecutionException.class, () -> secondWaiter.await(0)).getCause());
        assertSame(second, registry.findOwned(caller, right.terminalId()).orElseThrow());
        assertEquals(1, registry.size());
        firstWaiter.await(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentExplicitAndShutdownRequestsElectOneOwnerForTheSameStream(boolean retry) throws Exception {
        int contenders = 32;
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));
        if (retry) {
            CloseHandle previous = registry.beginClose(caller, opened.terminalId()).orElseThrow();
            assertTrue(registry.failClose(previous, new IllegalStateException("Previous cleanup failed")));
        }
        Reservation snapshot = registry.beginShutdown().getFirst();
        CyclicBarrier start = new CyclicBarrier(contenders);
        List<Future<CloseHandle>> requests = new ArrayList<>();
        List<CloseHandle> owners = new ArrayList<>();
        List<CloseWaiter> waiters = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < contenders; index++) {
                boolean explicit = index % 2 == 0;
                requests.add(executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return explicit ? registry.beginClose(caller, opened.terminalId()).orElseThrow()
                        : registry.beginClose(snapshot, CloseReason.SHUTDOWN).orElseThrow();
                }));
            }
            for (Future<CloseHandle> request : requests) {
                CloseHandle handle = request.get(5, TimeUnit.SECONDS);
                assertSame(entry, handle.reservation());
                assertEquals(opened.terminalId(), handle.terminalId());
                if (handle.decision() instanceof CloseAttempt) {
                    owners.add(handle);
                } else {
                    waiters.add(assertInstanceOf(CloseWaiter.class, handle.decision()));
                }
            }
        }
        assertEquals(1, owners.size());
        assertEquals(contenders - 1, waiters.size());
        assertFalse(registry.awaitEmpty(0));
        assertTrue(registry.completeClose(owners.getFirst()));
        assertTrue(registry.awaitEmpty(0));
        for (CloseWaiter waiter : waiters) {
            waiter.await(0);
        }
    }

    @Test
    void onlyTheOriginalOwnerCanCompleteAPublishedTerminal() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));
        CloseHandle owner = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        CloseHandle observer = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        CloseWaiter waiter = assertInstanceOf(CloseWaiter.class, observer.decision());
        Reservation copy = new Reservation(entry.operationId(), caller, entry.sessionId());
        IllegalStateException failure = new IllegalStateException("Invalid callback");
        assertThrows(NullPointerException.class, () -> registry.completeClose(null));
        assertThrows(NullPointerException.class, () -> registry.failClose(null, failure));
        assertThrows(NullPointerException.class, () -> registry.failClose(owner, null));

        List<CloseHandle> invalid = List.of(observer, new CloseHandle(copy, opened.terminalId(), owner.decision()),
            new CloseHandle(entry, SshTerminalId.newId(), owner.decision()));
        for (CloseHandle handle : invalid) {
            assertFalse(registry.completeClose(handle));
            assertFalse(registry.failClose(handle, failure));
        }
        assertThrows(TimeoutException.class, () -> waiter.await(0));
        assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertEquals(1, registry.size());
        assertTrue(registry.completeClose(owner));
        waiter.await(0);
        assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
        assertEquals(0, registry.size());
    }

    @Test
    void lateCallbacksCannotRemoveAReusedTerminalIdOrCompleteItsNewAttempt() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation first = reserve(registry);
        Opened opened = openedFor(first);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(first, opened, ATTACH_NANOS));
        CloseHandle prior = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        assertTrue(registry.completeClose(prior));
        assertFalse(registry.completeClose(prior));

        Reservation next = assertInstanceOf(Reservation.class, registry.reserve(caller, first.sessionId()));
        assertEquals(Publication.PUBLISHED, registry.publishOpened(next, opened, ATTACH_NANOS));
        CloseHandle owner = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        CloseWaiter waiter = assertInstanceOf(CloseWaiter.class,
            registry.beginClose(caller, opened.terminalId()).orElseThrow().decision());
        CloseHandle staleAttempt = new CloseHandle(next, opened.terminalId(), prior.decision());
        for (CloseHandle stale : List.of(prior, staleAttempt)) {
            assertFalse(registry.completeClose(stale));
            assertFalse(registry.failClose(stale, new IllegalStateException("Late callback")));
        }
        assertSame(next, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertThrows(TimeoutException.class, () -> waiter.await(0));
        assertTrue(registry.completeClose(owner));
        waiter.await(0);
        assertEquals(0, registry.size());
    }

    @Test
    void failedCloseRetainsBothIndexesAndCapacityAndSignalsTheOriginalFailure() throws InterruptedException {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));
        CloseHandle owner = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        CloseWaiter waiter = assertInstanceOf(CloseWaiter.class,
            registry.beginClose(caller, opened.terminalId()).orElseThrow().decision());
        assertThrows(TimeoutException.class, () -> waiter.await(0));
        CancellationException failure = new CancellationException("Cleanup interrupted");
        assertTrue(registry.failClose(owner, failure));
        assertFalse(registry.completeClose(owner));
        assertFalse(registry.failClose(owner, new IllegalStateException("Late failure")));
        assertSame(failure, assertThrows(ExecutionException.class, () -> waiter.await(0)).getCause());
        assertFalse(registry.release(entry));
        assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertEquals(1, registry.size());
        assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, entry.sessionId()));
        assertSame(entry, registry.beginShutdown().getFirst());
        assertFalse(registry.awaitEmpty(0));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retryRequiresAnAuthorizedTriggerAndKeepsTheOriginalSlotUntilSuccess(boolean shutdown) throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));
        CloseHandle first = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        CloseWaiter oldWaiter = assertInstanceOf(CloseWaiter.class,
            registry.beginClose(caller, opened.terminalId()).orElseThrow().decision());
        IllegalStateException failure = new IllegalStateException("First cleanup failed");
        assertTrue(registry.failClose(first, failure));
        assertTrue(registry.beginClose(UUID.randomUUID(), opened.terminalId()).isEmpty());
        assertTrue(registry.beginClose(entry, CloseReason.SHUTDOWN).isEmpty());
        assertTrue(registry.beginClose(entry, CloseReason.ATTACH_TIMEOUT).isEmpty());
        Reservation copy = new Reservation(entry.operationId(), caller, entry.sessionId());
        assertTrue(registry.beginClose(copy, CloseReason.EXPLICIT).isEmpty());

        CloseHandle retry = shutdown
            ? registry.beginClose(registry.beginShutdown().getFirst(), CloseReason.SHUTDOWN).orElseThrow()
            : registry.beginClose(caller, opened.terminalId()).orElseThrow();
        CloseAttempt owner = assertInstanceOf(CloseAttempt.class, retry.decision());
        assertEquals(shutdown ? CloseReason.SHUTDOWN : CloseReason.EXPLICIT, owner.reason());
        assertNotSame(first.decision(), owner);
        assertSame(entry, retry.reservation());
        assertEquals(opened.terminalId(), retry.terminalId());
        CloseWaiter newWaiter = assertInstanceOf(CloseWaiter.class,
            registry.beginClose(caller, opened.terminalId()).orElseThrow().decision());
        assertFalse(registry.completeClose(first));
        assertFalse(registry.failClose(first, new IllegalStateException("Late callback")));
        assertThrows(TimeoutException.class, () -> newWaiter.await(0));
        assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertFalse(registry.release(entry));
        assertEquals(1, registry.size());
        if (shutdown) {
            assertFalse(registry.awaitEmpty(0));
        } else {
            assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, entry.sessionId()));
        }

        assertTrue(registry.completeClose(retry));
        newWaiter.await(0);
        assertSame(failure, assertThrows(ExecutionException.class, () -> oldWaiter.await(0)).getCause());
        assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
        assertEquals(0, registry.size());
        if (shutdown) {
            assertTrue(registry.awaitEmpty(0));
        } else {
            assertTrue(registry.release(reserve(registry)));
        }
    }

    @Test
    void racingSuccessAndFailurePublishExactlyOneConsistentResult() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));
        CloseHandle owner = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        CloseWaiter waiter = assertInstanceOf(CloseWaiter.class,
            registry.beginClose(caller, opened.terminalId()).orElseThrow().decision());
        IllegalStateException failure = new IllegalStateException("Cleanup failed");
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> closing = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return registry.completeClose(owner);
            });
            start.await(5, TimeUnit.SECONDS);
            boolean failed = registry.failClose(owner, failure);
            boolean closed = closing.get(5, TimeUnit.SECONDS);
            assertNotEquals(closed, failed);
            if (closed) {
                waiter.await(0);
                assertEquals(0, registry.size());
                assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
            } else {
                assertSame(failure, assertThrows(ExecutionException.class, () -> waiter.await(0)).getCause());
                assertEquals(1, registry.size());
                assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
            }
        }
    }

    @Test
    void concurrentCallbacksPublishTheSameTerminalOnce() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Publication> first = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return registry.publishOpened(entry, opened, ATTACH_NANOS);
            });
            start.await(5, TimeUnit.SECONDS);
            Publication second = registry.publishOpened(entry, opened, ATTACH_NANOS);
            assertEquals(Set.of(Publication.PUBLISHED, Publication.ALREADY_INDEXED),
                new HashSet<>(List.of(first.get(5, TimeUnit.SECONDS), second)));
        }
        assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertEquals(1, registry.size());
    }

    @Test
    void racingShutdownAndPublicationKeepTheSameReservationInBothOutcomes() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Publication> publishing = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return registry.publishOpened(entry, opened, ATTACH_NANOS);
            });
            start.await(5, TimeUnit.SECONDS);
            assertSame(entry, registry.beginShutdown().getFirst());
            Publication result = publishing.get(5, TimeUnit.SECONDS);
            assertEquals(1, registry.size());
            if (result == Publication.PUBLISHED) {
                assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
                assertFalse(registry.release(entry));
            } else {
                assertEquals(Publication.STOPPING, result);
                assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
                CloseHandle compensation = registry.beginOpenCompensation(entry, opened).orElseThrow();
                assertFalse(registry.release(entry));
                assertTrue(registry.completeClose(compensation));
                assertTrue(registry.awaitEmpty(0));
            }
        }
    }

    @Test
    void concurrentOpeningsCannotExceedCapacity() throws Exception {
        int capacity = 4;
        int contenders = 32;
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(capacity);
        CountDownLatch ready = new CountDownLatch(contenders);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ReservationResult>> attempts = new ArrayList<>();
        Set<UUID> granted = new HashSet<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < contenders; index++) {
                SshSessionId parent = SshSessionId.newId();
                attempts.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return registry.reserve(caller, parent);
                }));
            }
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
            } finally {
                start.countDown();
            }
            for (Future<ReservationResult> attempt : attempts) {
                ReservationResult result = attempt.get(5, TimeUnit.SECONDS);
                if (result instanceof Reservation reservation) {
                    assertTrue(granted.add(reservation.operationId()));
                } else {
                    assertSame(Rejection.CAPACITY_EXCEEDED, result);
                }
            }
        }
        assertEquals(capacity, granted.size());
        assertEquals(capacity, registry.size());
        for (Reservation entry : registry.beginShutdown()) {
            assertTrue(granted.remove(entry.operationId()));
            assertTrue(registry.release(entry));
        }
        assertTrue(granted.isEmpty());
    }

    @Test
    void shutdownKeepsIndependentSnapshotsAndPermanentlyStopsAdmission() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation first = reserve(registry);
        Reservation second = reserve(registry);
        List<Reservation> snapshot = registry.beginShutdown();
        assertEquals(Set.of(first, second), Set.copyOf(snapshot));
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertSame(Rejection.STOPPING, registry.reserve(caller, SshSessionId.newId()));
        assertTrue(registry.release(first));
        assertEquals(2, snapshot.size());
        assertSame(second, registry.beginShutdown().getFirst());
        assertTrue(registry.release(second));
        assertTrue(registry.awaitEmpty(0));
        assertSame(Rejection.STOPPING, registry.reserve(caller, SshSessionId.newId()));
    }

    @Test
    void timeoutDoesNotReleaseUnfinishedOperations() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        assertThrows(IllegalStateException.class, () -> registry.awaitEmpty(0));
        Reservation pending = reserve(registry);
        registry.beginShutdown();
        assertFalse(registry.awaitEmpty(-1));
        assertFalse(registry.awaitEmpty(0));
        assertFalse(registry.awaitEmpty(TimeUnit.MILLISECONDS.toNanos(10)));
        assertSame(pending, registry.beginShutdown().getFirst());
        assertTrue(registry.release(pending));
        assertTrue(registry.awaitEmpty(0));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lastReleaseWakesAllShutdownWaiters(boolean published) throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation first = reserve(registry);
        Reservation second = reserve(registry);
        if (published) {
            assertEquals(Publication.PUBLISHED, registry.publishOpened(second, openedFor(second), ATTACH_NANOS));
        }
        registry.beginShutdown();
        CountDownLatch entering = new CountDownLatch(2);
        List<Future<Boolean>> waiters = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            try {
                for (int index = 0; index < 2; index++) {
                    waiters.add(executor.submit(() -> {
                        // 持锁发信号，释放方只有在等待方交出监视器后才能继续。
                        synchronized (registry) {
                            entering.countDown();
                            return registry.awaitEmpty(TimeUnit.SECONDS.toNanos(10));
                        }
                    }));
                }
                assertTrue(entering.await(3, TimeUnit.SECONDS));
                assertTrue(registry.release(first));
                assertFalse(registry.awaitEmpty(0));
                if (published) {
                    CloseHandle owner = registry.beginClose(second, CloseReason.SHUTDOWN).orElseThrow();
                    assertTrue(registry.completeClose(owner));
                } else {
                    assertTrue(registry.release(second));
                }
                for (Future<Boolean> waiter : waiters) {
                    assertTrue(waiter.get(3, TimeUnit.SECONDS));
                }
            } finally {
                waiters.forEach(waiter -> waiter.cancel(true));
            }
        }
    }

    @Test
    void interruptedWaitLeavesReservationAvailableForCleanup() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation pending = reserve(registry);
        registry.beginShutdown();
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> registry.awaitEmpty(TimeUnit.SECONDS.toNanos(1)));
        } finally {
            Thread.interrupted();
        }
        assertSame(pending, registry.beginShutdown().getFirst());
        assertTrue(registry.release(pending));
        assertTrue(registry.awaitEmpty(0));
    }

    @Test
    void bindingRejectsInvalidAndUnownedTargetsWithoutChangingCapacity() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        assertTrue(registry.beginAttach(caller, opened.terminalId()).isEmpty());
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, ATTACH_NANOS));
        assertThrows(NullPointerException.class, () -> registry.beginAttach(null, opened.terminalId()));
        assertThrows(NullPointerException.class, () -> registry.beginAttach(caller, null));
        assertThrows(NullPointerException.class, () -> registry.completeAttach(null, socket));
        assertThrows(NullPointerException.class, () -> registry.abortAttach(null));
        assertTrue(registry.beginAttach(UUID.randomUUID(), opened.terminalId()).isEmpty());
        assertTrue(registry.beginAttach(caller, SshTerminalId.newId()).isEmpty());
        assertEquals(1, registry.size());
        Attachment accepted = registry.beginAttach(UUID.fromString(caller.toString()), opened.terminalId()).orElseThrow();
        assertSame(entry, accepted.reservation());
        assertEquals(opened.terminalId(), accepted.terminalId());
    }

    @Test
    void concurrentHandshakesAcquireExactlyOneCandidateAndKeepOneSlot() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        registry.publishOpened(entry, opened, ATTACH_NANOS);
        CountDownLatch ready = new CountDownLatch(12);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Optional<Attachment>>> results = new ArrayList<>();
            try {
                for (int index = 0; index < 12; index++) {
                    results.add(workers.submit(() -> {
                        ready.countDown();
                        start.await();
                        return registry.beginAttach(caller, opened.terminalId());
                    }));
                }
                assertTrue(ready.await(3, TimeUnit.SECONDS));
            } finally {
                start.countDown();
            }
            List<Attachment> accepted = new ArrayList<>();
            for (Future<Optional<Attachment>> result : results) {
                result.get(3, TimeUnit.SECONDS).ifPresent(accepted::add);
            }
            assertEquals(1, accepted.size());
            assertEquals(1, registry.size());
            assertSame(entry, accepted.getFirst().reservation());
            assertTrue(registry.completeAttach(accepted.getFirst(), socket));
            assertFalse(registry.completeAttach(accepted.getFirst(), socket));
            assertTrue(registry.beginAttach(caller, opened.terminalId()).isEmpty());
        }
    }

    @Test
    void failedHandshakeCanRetryButOldOrCopiedCallbacksCannotClaimTheNewCandidate() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        registry.publishOpened(entry, opened, ATTACH_NANOS);
        Attachment first = registry.beginAttach(caller, opened.terminalId()).orElseThrow();
        Attachment copy = new Attachment(first.reservation(), first.terminalId(), first.connectionId());
        assertFalse(registry.completeAttach(copy, socket));
        assertFalse(registry.abortAttach(copy));
        assertTrue(registry.abortAttach(first));
        Attachment next = registry.beginAttach(caller, opened.terminalId()).orElseThrow();
        assertNotEquals(first.connectionId(), next.connectionId());
        assertFalse(registry.completeAttach(first, socket));
        assertFalse(registry.abortAttach(first));
        assertTrue(registry.completeAttach(next, socket));
        assertFalse(registry.abortAttach(next));
        assertEquals(1, registry.size());
    }

    @Test
    void shutdownRejectsBindingCallbacksAndCanCloseAnAttachingStream() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        registry.publishOpened(entry, opened, ATTACH_NANOS);
        Attachment candidate = registry.beginAttach(caller, opened.terminalId()).orElseThrow();
        registry.beginShutdown();
        assertTrue(registry.beginAttach(caller, opened.terminalId()).isEmpty());
        assertFalse(registry.completeAttach(candidate, socket));
        assertFalse(registry.abortAttach(candidate));
        assertThrows(NullPointerException.class, () -> registry.beginAttach(null, opened.terminalId()));
        assertThrows(NullPointerException.class, () -> registry.completeAttach(null, socket));
        assertThrows(NullPointerException.class, () -> registry.abortAttach(null));
        assertEquals(1, registry.size());
        CloseHandle close = registry.beginClose(entry, CloseReason.SHUTDOWN).orElseThrow();
        assertInstanceOf(CloseAttempt.class, close.decision());
        assertTrue(registry.completeClose(close));
        assertEquals(0, registry.size());
    }

    @Test
    void oldAttachmentCannotChangeANewOperationReusingTheSameTerminalId() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        registry.publishOpened(entry, opened, ATTACH_NANOS);
        Attachment old = registry.beginAttach(caller, opened.terminalId()).orElseThrow();
        assertTrue(registry.completeClose(registry.beginClose(caller, opened.terminalId()).orElseThrow()));
        Reservation replacement = reserve(registry);
        Opened reused = new Opened(opened.terminalId(), replacement.sessionId(), opened.size());
        assertEquals(Publication.PUBLISHED, registry.publishOpened(replacement, reused, ATTACH_NANOS));
        Attachment current = registry.beginAttach(caller, reused.terminalId()).orElseThrow();
        assertFalse(registry.completeAttach(old, socket));
        assertFalse(registry.abortAttach(old));
        assertTrue(registry.completeAttach(current, socket));
        assertEquals(1, registry.size());
    }

    @Test
    void activationCompetingWithExplicitCloseCannotReviveTheStream() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        registry.publishOpened(entry, opened, ATTACH_NANOS);
        Attachment candidate = registry.beginAttach(caller, opened.terminalId()).orElseThrow();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> activation = workers.submit(() -> {
                start.await();
                return registry.completeAttach(candidate, socket);
            });
            Future<CloseHandle> closing = workers.submit(() -> {
                start.await();
                return registry.beginClose(caller, opened.terminalId()).orElseThrow();
            });
            start.countDown();
            activation.get(3, TimeUnit.SECONDS);
            CloseHandle close = closing.get(3, TimeUnit.SECONDS);
            assertInstanceOf(CloseAttempt.class, close.decision());
            assertFalse(registry.completeAttach(candidate, socket));
            assertFalse(registry.abortAttach(candidate));
            assertEquals(1, registry.size());
            assertTrue(registry.completeClose(close));
            assertFalse(registry.completeAttach(candidate, socket));
            assertEquals(0, registry.size());
        }
    }

    @Test
    void cleanupFailureKeepsTheSlotAndCannotRestoreAnOldBinding() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        registry.publishOpened(entry, opened, ATTACH_NANOS);
        Attachment candidate = registry.beginAttach(caller, opened.terminalId()).orElseThrow();
        CloseHandle close = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        assertTrue(registry.failClose(close, new IllegalStateException("Synthetic cleanup failure")));
        assertEquals(1, registry.size());
        assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, SshSessionId.newId()));
        assertTrue(registry.beginAttach(caller, opened.terminalId()).isEmpty());
        assertFalse(registry.completeAttach(candidate, socket));
        assertFalse(registry.abortAttach(candidate));
        CloseHandle retry = registry.beginClose(caller, opened.terminalId()).orElseThrow();
        assertTrue(registry.completeClose(retry));
        assertEquals(0, registry.size());
    }

    @Test
    void hiddenCompensationCannotBeBoundEvenByItsOriginalCaller() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        registry.beginOpenCompensation(entry, opened).orElseThrow();
        assertTrue(registry.beginAttach(caller, opened.terminalId()).isEmpty());
        assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
        assertEquals(1, registry.size());
    }

    @Test
    void independentTerminalsKeepTheirOwnBindingGenerations() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation first = reserve(registry);
        Reservation second = reserve(registry);
        Opened firstOpened = openedFor(first);
        Opened secondOpened = openedFor(second);
        registry.publishOpened(first, firstOpened, ATTACH_NANOS);
        registry.publishOpened(second, secondOpened, ATTACH_NANOS);
        Attachment firstCandidate = registry.beginAttach(caller, firstOpened.terminalId()).orElseThrow();
        Attachment secondCandidate = registry.beginAttach(caller, secondOpened.terminalId()).orElseThrow();
        assertTrue(registry.abortAttach(firstCandidate));
        assertTrue(registry.completeAttach(secondCandidate, socket));
        assertFalse(registry.completeAttach(firstCandidate, socket));
        Attachment retried = registry.beginAttach(caller, firstOpened.terminalId()).orElseThrow();
        assertTrue(registry.completeAttach(retried, socket));
        assertEquals(2, registry.size());
    }

    private Reservation reserve(SshTerminalStreamRegistry registry) {
        return assertInstanceOf(Reservation.class, registry.reserve(caller, SshSessionId.newId()));
    }

    private static Opened openedFor(Reservation entry) {
        return new Opened(SshTerminalId.newId(), entry.sessionId(), new SshTerminalSize(80, 24));
    }
}
