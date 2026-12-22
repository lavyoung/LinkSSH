package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenRejection;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 验证原子占位、容量、身份与旧对象隔离，不使用真实 SSH 通道。
 */
class SshTerminalRegistryTest {

    private final UUID caller = UUID.randomUUID();
    private final SshSessionId session = SshSessionId.newId();
    private final SshTerminalPort.Channel channel = mock(SshTerminalPort.Channel.class);

    @Test
    void shouldCountOpeningAndActiveResourcesAndRecoverOnlyAfterRelease() {
        var registry = new SshTerminalRegistry(1);
        var reservation = reserve(registry, session);
        assertEquals(OpenRejection.ALREADY_OPEN, rejected(registry.reserve(caller, session)));
        assertEquals(OpenRejection.SESSION_NOT_AVAILABLE,
            rejected(registry.reserve(UUID.randomUUID(), session)));
        assertEquals(OpenRejection.CAPACITY_EXCEEDED,
            rejected(registry.reserve(caller, SshSessionId.newId())));
        assertTrue(registry.register(reservation, channel));
        assertFalse(registry.release(reservation));
        assertEquals(OpenRejection.CAPACITY_EXCEEDED,
            rejected(registry.reserve(caller, SshSessionId.newId())));
        var registration = registry.find(caller, reservation.terminalId()).orElseThrow();
        assertTrue(registry.remove(registration));
        var replacement = reserve(registry, session);
        assertTrue(registry.release(replacement));
        verifyNoInteractions(channel);
    }

    @Test
    void shouldRequireOriginalObjectsAndKeepNewReservationSafeFromLateResults() {
        var registry = new SshTerminalRegistry(1);
        var original = reserve(registry, session);
        var copy = new SshTerminalRegistry.Reservation(caller, session, original.terminalId());
        assertFalse(registry.register(copy, channel));
        assertFalse(registry.release(copy));
        assertTrue(registry.register(original, channel));
        assertFalse(registry.register(original, channel));
        assertTrue(registry.find(UUID.randomUUID(), original.terminalId()).isEmpty());
        var active = registry.find(caller, original.terminalId()).orElseThrow();
        assertFalse(registry.remove(new SshTerminalRegistry.Registration(original, channel)));
        assertTrue(registry.remove(active));
        var next = reserve(registry, session);
        assertNotEquals(original.terminalId(), next.terminalId());
        assertFalse(registry.remove(active));
        assertFalse(registry.release(original));
        assertFalse(registry.register(original, channel));
        assertTrue(registry.register(next, channel));
        assertSame(channel, registry.find(caller, next.terminalId()).orElseThrow().channel());
        verifyNoInteractions(channel);
    }

    @Test
    void shouldReleaseFailedOpeningButNotLetItPublishAfterNewOpening() {
        var registry = new SshTerminalRegistry(1);
        var failed = reserve(registry, session);
        assertTrue(registry.release(failed));
        assertFalse(registry.release(failed));
        var next = reserve(registry, session);
        assertFalse(registry.register(failed, channel));
        assertTrue(registry.register(next, channel));
        assertTrue(registry.find(caller, failed.terminalId()).isEmpty());
        verifyNoInteractions(channel);
    }

    @Test
    void shouldAllowOneReservationWhenThirtyTwoTasksRaceForSameSession() throws Exception {
        var registry = new SshTerminalRegistry(32);
        var start = new CountDownLatch(1);
        var tasks = new ArrayList<Future<SshTerminalRegistry.ReservationResult>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                tasks.add(executor.submit(() -> {
                    start.await();
                    return registry.reserve(caller, session);
                }));
            }
            start.countDown();
            int successes = 0;
            for (var task : tasks) {
                var result = task.get(5, TimeUnit.SECONDS);
                if (result instanceof SshTerminalRegistry.Reservation) successes++;
                else assertEquals(OpenRejection.ALREADY_OPEN, rejected(result));
            }
            assertEquals(1, successes);
        }
    }

    @Test
    void shouldNotExceedGlobalCapacityWhenDifferentSessionsRace() throws Exception {
        var registry = new SshTerminalRegistry(4);
        var start = new CountDownLatch(1);
        var tasks = new ArrayList<Future<SshTerminalRegistry.ReservationResult>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                tasks.add(executor.submit(() -> {
                    start.await();
                    return registry.reserve(caller, SshSessionId.newId());
                }));
            }
            start.countDown();
            int successes = 0;
            for (var task : tasks) {
                var result = task.get(5, TimeUnit.SECONDS);
                if (result instanceof SshTerminalRegistry.Reservation) successes++;
                else assertEquals(OpenRejection.CAPACITY_EXCEEDED, rejected(result));
            }
            assertEquals(4, successes);
        }
    }

    @Test
    void shouldRejectInvalidInputsBeforeChangingStateAndRedactOwnership() {
        assertThrows(IllegalArgumentException.class, () -> new SshTerminalRegistry(0));
        assertThrows(IllegalArgumentException.class, () -> new SshTerminalRegistry(1025));
        var registry = new SshTerminalRegistry(1);
        assertThrows(NullPointerException.class, () -> registry.reserve(null, session));
        assertThrows(NullPointerException.class, () -> registry.reserve(caller, null));
        assertThrows(NullPointerException.class, () -> registry.find(null, null));
        assertThrows(NullPointerException.class, () -> registry.release(null));
        assertThrows(NullPointerException.class, () -> registry.remove(null));
        var reservation = reserve(registry, session);
        assertThrows(NullPointerException.class, () -> registry.register(reservation, null));
        assertTrue(registry.register(reservation, channel));
        assertEquals("Reservation[redacted]", reservation.toString());
        assertEquals("Registration[redacted]", registry.find(caller, reservation.terminalId()).orElseThrow().toString());
        verifyNoInteractions(channel);
    }

    private SshTerminalRegistry.Reservation reserve(SshTerminalRegistry registry, SshSessionId sessionId) {
        return assertInstanceOf(SshTerminalRegistry.Reservation.class, registry.reserve(caller, sessionId));
    }

    private static OpenRejection rejected(SshTerminalRegistry.ReservationResult result) {
        return assertInstanceOf(SshTerminalRegistry.Rejected.class, result).reason();
    }
}
