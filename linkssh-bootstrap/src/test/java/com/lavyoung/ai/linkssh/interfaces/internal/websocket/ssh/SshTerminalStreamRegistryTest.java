package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Publication;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Rejection;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.ReservationResult;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端流的预留、双索引发布、调用者隔离与停止协调，不打开真实 SSH 通道。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamRegistryTest {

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
        assertTrue(registry.release(pending));
        assertFalse(registry.release(published));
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
                assertTrue(registry.release(entry));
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

    @Test
    void lastReleaseWakesAllShutdownWaiters() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        Reservation first = reserve(registry);
        Reservation second = reserve(registry);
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
                assertTrue(registry.release(second));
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

    private Reservation reserve(SshTerminalStreamRegistry registry) {
        return assertInstanceOf(Reservation.class, registry.reserve(caller, SshSessionId.newId()));
    }

    private static Opened openedFor(Reservation entry) {
        return new Opened(SshTerminalId.newId(), entry.sessionId(), new SshTerminalSize(80, 24));
    }
}
