package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshHostKeyProbePort.Observation;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证首次信任确认的期限、归属、容量及并发单次消费规则。
 */
class HostKeyConfirmationRegistryTest {

    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final Duration LIFETIME = Duration.ofMinutes(2);
    private final UUID caller = UUID.randomUUID();
    private final HostId host = HostId.newId();
    private final Observation observation = new Observation(
            new SshEndpoint("127.0.0.1", 22, "test-user"), "ssh-ed25519",
            new SshHostKeyFingerprint("SHA256:" + "A".repeat(43)));

    @Test
    void shouldRetainObservationAndConsumeExactlyOnce() {
        HostKeyConfirmationRegistry registry = registry(2);
        var challenge = registry.issue(caller, host, observation).orElseThrow();
        assertEquals(NOW.plus(LIFETIME), challenge.expiresAt());
        var pending = registry.consume(challenge.confirmationId(), caller, host).orElseThrow();
        assertEquals(caller, pending.callerSessionId());
        assertEquals(host, pending.hostId());
        assertSame(observation, pending.observation());
        assertEquals(challenge.expiresAt(), pending.expiresAt());
        assertTrue(registry.consume(challenge.confirmationId(), caller, host).isEmpty());
    }

    @Test
    void shouldKeepRecordAfterWrongCallerOrWrongHostRequest() {
        HostKeyConfirmationRegistry registry = registry(2);
        var challenge = registry.issue(caller, host, observation).orElseThrow();
        assertTrue(registry.consume(challenge.confirmationId(), UUID.randomUUID(), host).isEmpty());
        assertTrue(registry.consume(challenge.confirmationId(), caller, HostId.newId()).isEmpty());
        assertTrue(registry.consume(UUID.randomUUID(), caller, host).isEmpty());
        assertTrue(registry.consume(challenge.confirmationId(), caller, host).isPresent());
    }

    @Test
    void shouldExpireAtExactDeadlineAndReleaseCapacity() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        HostKeyConfirmationRegistry registry = new HostKeyConfirmationRegistry(clock, LIFETIME, 1);
        var challenge = registry.issue(caller, host, observation).orElseThrow();
        assertTrue(registry.issue(caller, host, observation).isEmpty());
        when(clock.instant()).thenReturn(NOW.plus(LIFETIME));
        assertTrue(registry.consume(challenge.confirmationId(), caller, host).isEmpty());
        assertTrue(registry.issue(caller, host, observation).isPresent());
    }

    @Test
    void shouldAcceptRecordJustBeforeDeadline() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        HostKeyConfirmationRegistry registry = new HostKeyConfirmationRegistry(clock, LIFETIME, 1);
        var challenge = registry.issue(caller, host, observation).orElseThrow();
        when(clock.instant()).thenReturn(challenge.expiresAt().minusNanos(1));
        assertTrue(registry.consume(challenge.confirmationId(), caller, host).isPresent());
    }

    @Test
    void shouldNotEvictUnexpiredRecordWhenFull() {
        HostKeyConfirmationRegistry registry = registry(1);
        var challenge = registry.issue(caller, host, observation).orElseThrow();
        assertTrue(registry.issue(UUID.randomUUID(), HostId.newId(), observation).isEmpty());
        assertTrue(registry.consume(challenge.confirmationId(), caller, host).isPresent());
        assertTrue(registry.issue(caller, host, observation).isPresent());
    }

    @Test
    void shouldRegenerateCollidingConfirmationIdWithoutReplacingRecord() {
        HostKeyConfirmationRegistry registry = registry(2);
        UUID first = UUID.randomUUID();
        UUID replacement = UUID.randomUUID();
        HostId otherHost = HostId.newId();
        try (var uuids = mockStatic(UUID.class)) {
            uuids.when(UUID::randomUUID).thenReturn(first, first, replacement);
            assertEquals(first, registry.issue(caller, host, observation).orElseThrow().confirmationId());
            assertEquals(replacement,
                    registry.issue(caller, otherHost, observation).orElseThrow().confirmationId());
        }
        assertEquals(host, registry.consume(first, caller, host).orElseThrow().hostId());
        assertEquals(otherHost, registry.consume(replacement, caller, otherHost).orElseThrow().hostId());
    }

    @Test
    void shouldAllowOnlyOneConcurrentConsumer() throws Exception {
        HostKeyConfirmationRegistry registry = registry(2);
        var challenge = registry.issue(caller, host, observation).orElseThrow();
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> attempts = new ArrayList<>();
            try {
                for (int index = 0; index < 8; index++) {
                    attempts.add(executor.submit(() -> {
                        ready.countDown();
                        assertTrue(start.await(2, TimeUnit.SECONDS));
                        return registry.consume(challenge.confirmationId(), caller, host).isPresent();
                    }));
                }
                assertTrue(ready.await(2, TimeUnit.SECONDS));
                start.countDown();
                int consumed = 0;
                for (Future<Boolean> attempt : attempts) {
                    if (attempt.get(2, TimeUnit.SECONDS)) {
                        consumed++;
                    }
                }
                assertEquals(1, consumed);
            } finally {
                start.countDown();
                attempts.forEach(attempt -> attempt.cancel(true));
            }
        }
    }

    @Test
    void shouldRejectInvalidConfiguration() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        assertThrows(NullPointerException.class, () -> new HostKeyConfirmationRegistry(null, LIFETIME, 1));
        assertThrows(NullPointerException.class, () -> new HostKeyConfirmationRegistry(clock, null, 1));
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofNanos(-1), Duration.ofMinutes(5).plusNanos(1))) {
            assertThrows(IllegalArgumentException.class, () -> new HostKeyConfirmationRegistry(clock, invalid, 1));
        }
        for (int invalid : List.of(0, -1, 1025)) {
            assertThrows(IllegalArgumentException.class, () -> new HostKeyConfirmationRegistry(clock, LIFETIME, invalid));
        }
        assertDoesNotThrow(() -> new HostKeyConfirmationRegistry(clock, Duration.ofMinutes(5), 1024));
    }

    @Test
    void shouldRejectMissingArgumentsAndRedactChallengeDescription() {
        HostKeyConfirmationRegistry registry = registry(2);
        assertThrows(NullPointerException.class, () -> registry.issue(null, host, observation));
        assertThrows(NullPointerException.class, () -> registry.issue(caller, null, observation));
        assertThrows(NullPointerException.class, () -> registry.issue(caller, host, null));
        var challenge = registry.issue(caller, host, observation).orElseThrow();
        assertThrows(NullPointerException.class, () -> registry.consume(null, caller, host));
        assertThrows(NullPointerException.class, () -> registry.consume(challenge.confirmationId(), null, host));
        assertThrows(NullPointerException.class, () -> registry.consume(challenge.confirmationId(), caller, null));
        assertFalse(challenge.toString().contains(challenge.confirmationId().toString()));
        assertTrue(registry.consume(challenge.confirmationId(), caller, host).isPresent());
    }

    private static HostKeyConfirmationRegistry registry(int capacity) {
        return new HostKeyConfirmationRegistry(Clock.fixed(NOW, ZoneOffset.UTC), LIFETIME, capacity);
    }
}
