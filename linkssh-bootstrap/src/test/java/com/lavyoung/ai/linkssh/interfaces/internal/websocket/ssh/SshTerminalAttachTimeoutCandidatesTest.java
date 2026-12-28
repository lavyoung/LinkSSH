package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseAttempt;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.CloseHandle;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Publication;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Rejection;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证绑定超时候选快照不改变资源所有权、关闭状态或流额度。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalAttachTimeoutCandidatesTest {

    @Test
    void openingAndUnexpiredStreamsAreNotCandidates() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        reserve(registry);
        Reservation waiting = reserve(registry);
        assertEquals(Publication.PUBLISHED,
            registry.publishOpened(waiting, openedFor(waiting), Long.MAX_VALUE));
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        assertEquals(2, registry.size());
    }

    @Test
    void snapshotKeepsTheOriginalReservationWithoutClaimingCloseOrReleasingCapacity() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        publishExpired(registry, entry, opened);
        List<Reservation> snapshot = registry.findAttachTimeoutCandidates();
        assertSame(entry, snapshot.getFirst());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertEquals(snapshot, registry.findAttachTimeoutCandidates());
        assertSame(entry, registry.findOwned(entry.callerSessionId(), opened.terminalId()).orElseThrow());
        assertEquals(1, registry.size());
        assertSame(Rejection.CAPACITY_EXCEEDED,
            registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
        CloseHandle owner = registry.beginClose(entry, CloseReason.ATTACH_TIMEOUT).orElseThrow();
        assertInstanceOf(CloseAttempt.class, owner.decision());
        assertTrue(registry.completeClose(owner));
        assertEquals(0, registry.size());
        assertSame(entry, snapshot.getFirst());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closingAndFailedStreamsAreExcludedWithoutReleasingCapacity(boolean fail) {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        publishExpired(registry, entry, openedFor(entry));
        CloseHandle owner = registry.beginClose(entry, CloseReason.ATTACH_TIMEOUT).orElseThrow();
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        if (fail) {
            assertTrue(registry.failClose(owner, new IllegalStateException("Synthetic cleanup failure")));
            assertTrue(registry.beginClose(entry, CloseReason.ATTACH_TIMEOUT).isEmpty());
        }
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        assertEquals(1, registry.size());
        assertSame(Rejection.CAPACITY_EXCEEDED,
            registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
    }

    @Test
    void hiddenOpenCompensationNeverBecomesATimeoutCandidate() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        CloseHandle compensation = registry.beginOpenCompensation(entry, opened).orElseThrow();
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        assertTrue(registry.failClose(compensation, new IllegalStateException("Synthetic compensation failure")));
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        assertTrue(registry.findOwned(entry.callerSessionId(), opened.terminalId()).isEmpty());
        assertEquals(1, registry.size());
    }

    @Test
    void aLateSnapshotCannotCloseAReplacementWithTheSameTerminalId() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation original = reserve(registry);
        Opened opened = openedFor(original);
        publishExpired(registry, original, opened);
        List<Reservation> oldSnapshot = registry.findAttachTimeoutCandidates();
        CloseHandle originalClose = registry.beginClose(original, CloseReason.EXPLICIT).orElseThrow();
        assertTrue(registry.completeClose(originalClose));

        Reservation replacement = assertInstanceOf(Reservation.class,
            registry.reserve(original.callerSessionId(), original.sessionId()));
        assertEquals(Publication.PUBLISHED, registry.publishOpened(replacement, opened, Long.MAX_VALUE));
        assertTrue(registry.beginClose(oldSnapshot.getFirst(), CloseReason.ATTACH_TIMEOUT).isEmpty());
        assertSame(replacement, registry.findOwned(original.callerSessionId(), opened.terminalId()).orElseThrow());
        assertEquals(1, registry.size());
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
    }

    @Test
    void anEqualCopyCannotUseTheOriginalSnapshotsAuthority() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation original = reserve(registry);
        publishExpired(registry, original, openedFor(original));
        Reservation candidate = registry.findAttachTimeoutCandidates().getFirst();
        Reservation copy = new Reservation(candidate.operationId(), candidate.callerSessionId(), candidate.sessionId());
        assertEquals(candidate, copy);
        assertNotSame(candidate, copy);
        assertTrue(registry.beginClose(copy, CloseReason.ATTACH_TIMEOUT).isEmpty());
        assertInstanceOf(CloseAttempt.class,
            registry.beginClose(candidate, CloseReason.ATTACH_TIMEOUT).orElseThrow().decision());
    }

    @Test
    void stoppingSuppressesNewSnapshotsButRetainsCleanupOwnership() {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        publishExpired(registry, entry, openedFor(entry));
        List<Reservation> snapshot = registry.findAttachTimeoutCandidates();
        assertSame(entry, registry.beginShutdown().getFirst());
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        assertSame(entry, snapshot.getFirst());
        assertEquals(1, registry.size());
        CloseHandle shutdown = registry.beginClose(entry, CloseReason.SHUTDOWN).orElseThrow();
        assertTrue(registry.completeClose(shutdown));
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        assertEquals(0, registry.size());
    }

    @Test
    void concurrentScansAndExplicitCloseKeepSnapshotsValidAndIndexesConsistent() throws Exception {
        SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
        Reservation entry = reserve(registry);
        Opened opened = openedFor(entry);
        publishExpired(registry, entry, opened);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Void>> scans = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 8; index++) {
                scans.add(executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    for (int round = 0; round < 100; round++) {
                        List<Reservation> snapshot = registry.findAttachTimeoutCandidates();
                        assertTrue(snapshot.isEmpty() || snapshot.size() == 1);
                        if (!snapshot.isEmpty()) {
                            assertSame(entry, snapshot.getFirst());
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            CloseHandle owner = registry.beginClose(entry, CloseReason.EXPLICIT).orElseThrow();
            assertTrue(registry.completeClose(owner));
            for (Future<Void> scan : scans) {
                scan.get(5, TimeUnit.SECONDS);
            }
        } finally {
            start.countDown();
        }
        assertEquals(0, registry.size());
        assertTrue(registry.findOwned(entry.callerSessionId(), opened.terminalId()).isEmpty());
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
    }

    private static Reservation reserve(SshTerminalStreamRegistry registry) {
        return assertInstanceOf(Reservation.class,
            registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
    }

    private static Opened openedFor(Reservation entry) {
        return new Opened(SshTerminalId.newId(), entry.sessionId(), new SshTerminalSize(80, 24));
    }

    private static void publishExpired(SshTerminalStreamRegistry registry, Reservation entry, Opened opened) {
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, 1));
        await().atMost(5, TimeUnit.SECONDS).untilAsserted(() ->
            assertTrue(registry.findAttachTimeoutCandidates().contains(entry)));
    }
}
