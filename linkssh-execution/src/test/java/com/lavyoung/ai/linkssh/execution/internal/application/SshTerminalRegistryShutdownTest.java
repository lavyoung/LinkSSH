package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenRejection;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 验证停止与登记的原子协调及锁外清理所需的快照契约。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(10)
class SshTerminalRegistryShutdownTest {
    private final UUID caller = UUID.randomUUID();
    private final SshSessionId sessionId = SshSessionId.newId();
    private final SshTerminalPort.Channel channel = mock(SshTerminalPort.Channel.class);

    @Test
    void shouldRejectNewReservationsAndLateRegistrationAfterShutdown() {
        SshTerminalRegistry registry = new SshTerminalRegistry(2);
        SshTerminalRegistry.Reservation pending = reserve(registry, sessionId);
        assertTrue(registry.beginShutdown().isEmpty());
        assertFalse(registry.register(pending, channel));
        assertEquals(OpenRejection.SESSION_NOT_AVAILABLE,
            assertInstanceOf(SshTerminalRegistry.Rejected.class,
                registry.reserve(caller, SshSessionId.newId())).reason());
        assertTrue(registry.release(pending));
        assertFalse(registry.release(pending));
        assertTrue(registry.beginShutdown().isEmpty());
        verifyNoInteractions(channel);
    }

    @Test
    void shouldKeepOriginalRegistrationsUntilExplicitRemovalAndReturnImmutableSnapshot() {
        SshTerminalRegistry registry = new SshTerminalRegistry(2);
        SshTerminalRegistry.Reservation active = reserve(registry, sessionId);
        SshTerminalRegistry.Reservation pending = reserve(registry, SshSessionId.newId());
        assertTrue(registry.register(active, channel));
        SshTerminalRegistry.Registration registration = registry.find(caller, active.terminalId()).orElseThrow();
        List<SshTerminalRegistry.Registration> snapshot = registry.beginShutdown();
        assertEquals(1, snapshot.size());
        assertSame(registration, snapshot.getFirst());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertSame(registration, registry.find(caller, active.terminalId()).orElseThrow());
        assertSame(registration, registry.beginShutdown().getFirst());
        assertFalse(registry.release(active));
        assertFalse(registry.register(pending, channel));
        assertTrue(registry.release(pending));
        assertTrue(registry.remove(registration));
        assertTrue(registry.beginShutdown().isEmpty());
        assertSame(registration, snapshot.getFirst());
        assertFalse(registry.remove(registration));
        verifyNoInteractions(channel);
    }

    @Test
    void shouldRemainStoppedAfterRemovingEveryActiveRegistration() {
        SshTerminalRegistry registry = new SshTerminalRegistry(1);
        SshTerminalRegistry.Reservation active = reserve(registry, sessionId);
        assertTrue(registry.register(active, channel));
        assertTrue(registry.remove(registry.beginShutdown().getFirst()));
        assertEquals(OpenRejection.SESSION_NOT_AVAILABLE,
            assertInstanceOf(SshTerminalRegistry.Rejected.class, registry.reserve(caller, sessionId)).reason());
        verifyNoInteractions(channel);
    }

    @RepeatedTest(15)
    void shouldEitherIncludeRacingRegistrationInSnapshotOrRejectIt() throws Exception {
        SshTerminalRegistry registry = new SshTerminalRegistry(1);
        SshTerminalRegistry.Reservation pending = reserve(registry, sessionId);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> registered = executor.submit(() -> {
                start.await();
                return registry.register(pending, channel);
            });
            Future<List<SshTerminalRegistry.Registration>> stopped = executor.submit(() -> {
                start.await();
                return registry.beginShutdown();
            });
            start.countDown();
            boolean accepted = registered.get(5, TimeUnit.SECONDS);
            List<SshTerminalRegistry.Registration> snapshot = stopped.get(5, TimeUnit.SECONDS);
            if (accepted) {
                assertEquals(1, snapshot.size());
                assertSame(channel, snapshot.getFirst().channel());
                assertSame(pending, snapshot.getFirst().reservation());
            } else {
                assertTrue(snapshot.isEmpty());
                assertTrue(registry.release(pending));
            }
            assertFalse(registry.register(pending, channel));
            verifyNoInteractions(channel);
        }
    }

    private SshTerminalRegistry.Reservation reserve(SshTerminalRegistry registry, SshSessionId parent) {
        return assertInstanceOf(SshTerminalRegistry.Reservation.class, registry.reserve(caller, parent));
    }
}
