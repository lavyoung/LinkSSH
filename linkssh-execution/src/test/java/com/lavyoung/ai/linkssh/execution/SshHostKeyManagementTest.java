package com.lavyoung.ai.linkssh.execution;

import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证首次信任公开契约的参数边界、确认标识脱敏及诊断原因保留。
 */
class SshHostKeyManagementTest {

    private final UUID caller = UUID.randomUUID();
    private final HostId host = HostId.newId();
    private final UUID confirmation = UUID.randomUUID();
    private final SshEndpoint endpoint = new SshEndpoint("host.invalid", 22, "test-user");
    private final SshHostKeyFingerprint fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
    private final Instant expiry = Instant.parse("2026-12-17T01:00:00Z");

    @Test
    void shouldAcceptPositiveTimeoutIncludingUpperBoundary() {
        for (Duration timeout : List.of(Duration.ofNanos(1), Duration.ofSeconds(30))) {
            var command = new SshHostKeyManagement.ProbeCommand(caller, host, timeout);
            assertEquals(caller, command.callerSessionId());
            assertEquals(host, command.hostId());
            assertEquals(timeout, command.timeout());
        }
    }

    @Test
    void shouldRejectMissingProbeIdentityAndInvalidTimeout() {
        var timeout = Duration.ofSeconds(1);
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.ProbeCommand(null, host, timeout));
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.ProbeCommand(caller, null, timeout));
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.ProbeCommand(caller, host, null));
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofNanos(-1), Duration.ofSeconds(30).plusNanos(1))) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SshHostKeyManagement.ProbeCommand(caller, host, invalid));
        }
    }

    @Test
    void shouldValidateConfirmationAndHideTokenFromDefaultDescription() {
        var command = new SshHostKeyManagement.ConfirmCommand(caller, host, confirmation);
        assertEquals(caller, command.callerSessionId());
        assertEquals(host, command.hostId());
        assertEquals(confirmation, command.confirmationId());
        assertFalse(command.toString().contains(confirmation.toString()));
        assertThrows(NullPointerException.class,
                () -> new SshHostKeyManagement.ConfirmCommand(null, host, confirmation));
        assertThrows(NullPointerException.class,
                () -> new SshHostKeyManagement.ConfirmCommand(caller, null, confirmation));
        assertThrows(NullPointerException.class,
                () -> new SshHostKeyManagement.ConfirmCommand(caller, host, null));
    }

    @Test
    void shouldRetainObservedIdentityAndRedactChallengeDescription() {
        var challenge = new SshHostKeyManagement.Challenge(
                confirmation, host, endpoint, " ssh-ed25519 ", fingerprint, expiry);
        assertEquals(confirmation, challenge.confirmationId());
        assertEquals(host, challenge.hostId());
        assertEquals(endpoint, challenge.endpoint());
        assertEquals("ssh-ed25519", challenge.keyAlgorithm());
        assertEquals(fingerprint, challenge.fingerprint());
        assertEquals(expiry, challenge.expiresAt());
        assertFalse(challenge.toString().contains(confirmation.toString()));
    }

    @Test
    void shouldRejectIncompleteChallenge() {
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.Challenge(
                null, host, endpoint, "ssh-ed25519", fingerprint, expiry));
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.Challenge(
                confirmation, null, endpoint, "ssh-ed25519", fingerprint, expiry));
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.Challenge(
                confirmation, host, null, "ssh-ed25519", fingerprint, expiry));
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.Challenge(
                confirmation, host, endpoint, null, fingerprint, expiry));
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.Challenge(
                confirmation, host, endpoint, "ssh-ed25519", null, expiry));
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.Challenge(
                confirmation, host, endpoint, "ssh-ed25519", fingerprint, null));
        assertThrows(IllegalArgumentException.class, () -> new SshHostKeyManagement.Challenge(
                confirmation, host, endpoint, " \t ", fingerprint, expiry));
    }

    @Test
    void shouldKeepCauseAndSuppressedDiagnosticsWithoutCopyingMessages() {
        var raw = new IllegalStateException("synthetic-sensitive-diagnostic-marker");
        var cleanup = new IllegalStateException("synthetic-cleanup-marker");
        raw.addSuppressed(cleanup);
        for (var failure : SshHostKeyManagement.ProbeFailure.values()) {
            var exception = new SshHostKeyManagement.ProbeException(failure, raw);
            assertEquals(failure, exception.failure());
            assertSame(raw, exception.getCause());
            assertSame(cleanup, exception.getCause().getSuppressed()[0]);
            assertFalse(exception.getMessage().contains("synthetic-sensitive"));
            assertFalse(exception.getMessage().contains("synthetic-cleanup"));
        }
        assertThrows(NullPointerException.class, () -> new SshHostKeyManagement.ProbeException(null, raw));
    }
}
