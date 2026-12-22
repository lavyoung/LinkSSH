package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证连接归属的身份隔离、容量与迟到释放，不建立网络连接。
 */
class SshSessionOwnershipTest {

    private final UUID caller = UUID.randomUUID();
    private final SshSessionId session = SshSessionId.newId();

    @Test
    void shouldReturnOnlyOwnersOriginalRecordAndNeverOverwriteIt() {
        var owners = new SshSessionOwnership(2);
        var original = owners.reserve(caller, session).orElseThrow();
        assertSame(original, owners.find(caller, session).orElseThrow());
        assertTrue(owners.find(UUID.randomUUID(), session).isEmpty());
        assertTrue(owners.find(caller, SshSessionId.newId()).isEmpty());
        assertTrue(owners.reserve(caller, session).isEmpty());
        assertTrue(owners.reserve(UUID.randomUUID(), session).isEmpty());
        assertSame(original, owners.find(caller, session).orElseThrow());
        assertEquals("Ownership[redacted]", original.toString());
    }

    @Test
    void shouldCountPendingReservationsAndRecoverAfterRelease() {
        var owners = new SshSessionOwnership(1);
        var original = owners.reserve(caller, session).orElseThrow();
        var another = SshSessionId.newId();
        assertTrue(owners.reserve(caller, another).isEmpty());
        assertTrue(owners.release(original));
        assertFalse(owners.release(original));
        assertTrue(owners.find(caller, session).isEmpty());
        assertTrue(owners.reserve(caller, another).isPresent());
    }

    @Test
    void shouldRejectEquivalentCopiesAndLateReleaseAfterNewOwnership() {
        var owners = new SshSessionOwnership(1);
        var original = owners.reserve(caller, session).orElseThrow();
        assertFalse(owners.release(new SshSessionOwnership.Ownership(caller, session)));
        assertSame(original, owners.find(caller, session).orElseThrow());
        assertTrue(owners.release(original));
        var replacementCaller = UUID.randomUUID();
        var replacement = owners.reserve(replacementCaller, session).orElseThrow();
        assertFalse(owners.release(original));
        assertTrue(owners.find(caller, session).isEmpty());
        assertSame(replacement, owners.find(replacementCaller, session).orElseThrow());
    }

    @Test
    void shouldPermitOnlyOneOwnerDuringSameSessionRace() throws Exception {
        var owners = new SshSessionOwnership(32);
        var start = new CountDownLatch(1);
        var tasks = new ArrayList<Future<Optional<SshSessionOwnership.Ownership>>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                var candidate = UUID.randomUUID();
                tasks.add(executor.submit(() -> {
                    start.await();
                    return owners.reserve(candidate, session);
                }));
            }
            start.countDown();
            int winners = 0;
            for (var task : tasks) {
                var ownership = task.get(5, TimeUnit.SECONDS);
                if (ownership.isPresent()) {
                    winners++;
                    var winner = ownership.orElseThrow();
                    assertSame(winner, owners.find(winner.callerSessionId(), session).orElseThrow());
                }
            }
            assertEquals(1, winners);
        }
    }

    @Test
    void shouldRespectGlobalLimitDuringDifferentSessionRace() throws Exception {
        var owners = new SshSessionOwnership(4);
        var start = new CountDownLatch(1);
        var tasks = new ArrayList<Future<Optional<SshSessionOwnership.Ownership>>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                tasks.add(executor.submit(() -> {
                    start.await();
                    return owners.reserve(caller, SshSessionId.newId());
                }));
            }
            start.countDown();
            var winners = new ArrayList<SshSessionOwnership.Ownership>();
            for (var task : tasks) task.get(5, TimeUnit.SECONDS).ifPresent(winners::add);
            assertEquals(4, winners.size());
            for (var winner : winners) assertTrue(owners.release(winner));
            assertTrue(owners.reserve(caller, session).isPresent());
        }
    }

    @Test
    void shouldRejectInvalidArgumentsBeforeChangingState() {
        assertThrows(IllegalArgumentException.class, () -> new SshSessionOwnership(0));
        assertThrows(IllegalArgumentException.class, () -> new SshSessionOwnership(1025));
        var owners = new SshSessionOwnership(1);
        assertThrows(NullPointerException.class, () -> owners.reserve(null, session));
        assertThrows(NullPointerException.class, () -> owners.reserve(caller, null));
        assertThrows(NullPointerException.class, () -> owners.find(null, session));
        assertThrows(NullPointerException.class, () -> owners.find(caller, null));
        assertThrows(NullPointerException.class, () -> owners.release(null));
        assertThrows(NullPointerException.class, () -> new SshSessionOwnership.Ownership(null, session));
        assertThrows(NullPointerException.class, () -> new SshSessionOwnership.Ownership(caller, null));
        assertTrue(owners.reserve(caller, session).isPresent());
    }
}
