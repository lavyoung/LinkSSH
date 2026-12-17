package com.lavyoung.ai.linkssh.execution.internal.application;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshHostKeyProbePort;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证公钥观察、确认记录与 Host 公开门面的编排，不访问真实网络或数据库。
 */
class SshHostKeyApplicationServiceTest {

    private final HostManagement hosts = mock(HostManagement.class);
    private final SshHostKeyProbePort probes = mock(SshHostKeyProbePort.class);
    private final SshHostKeyApplicationService service = new SshHostKeyApplicationService(hosts, probes);
    private final UUID caller = UUID.randomUUID();
    private final HostId hostId = HostId.newId();
    private final SshEndpoint endpoint = new SshEndpoint("host.invalid", 22, "test-user");
    private final SshHostKeyFingerprint fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
    private final Duration timeout = Duration.ofSeconds(3);

    @Test
    void shouldIssueChallengeAndSaveOnlyServerObservedIdentityOnExplicitConfirmation() throws Exception {
        stubSuccessfulProbe();
        var challenge = issue();
        assertEquals(hostId, challenge.hostId());
        assertEquals(endpoint, challenge.endpoint());
        assertEquals("ssh-ed25519", challenge.keyAlgorithm());
        assertEquals(fingerprint, challenge.fingerprint());
        verify(hosts, never()).confirmHostKey(any());
        when(hosts.confirmHostKey(any())).thenReturn(HostManagement.HostKeyConfirmationResult.CONFIRMED);

        assertEquals(SshHostKeyManagement.ConfirmationResult.CONFIRMED, service.confirm(confirm(challenge)));
        assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION, service.confirm(confirm(challenge)));
        var order = inOrder(hosts, probes);
        order.verify(hosts).findById(hostId);
        order.verify(probes).probe(endpoint, timeout);
        order.verify(hosts).findById(hostId);
        order.verify(hosts).confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
                hostId, endpoint, "ssh-ed25519", fingerprint));
        order.verifyNoMoreInteractions();
    }

    @Test
    void shouldRejectMissingOrTrustedHostBeforeNetworkAccess() throws Exception {
        when(hosts.findById(hostId)).thenReturn(Optional.empty(), Optional.of(details(endpoint, true)));
        assertEquals(SshHostKeyManagement.ProbeRejection.HOST_NOT_FOUND, service.probe(command()));
        assertEquals(SshHostKeyManagement.ProbeRejection.HOST_ALREADY_TRUSTED, service.probe(command()));
        verifyNoInteractions(probes);
        verify(hosts, never()).confirmHostKey(any());
    }

    @Test
    void shouldRejectDeletedOrNewlyTrustedHostAfterProbe() throws Exception {
        when(probes.probe(endpoint, timeout)).thenReturn(observation(endpoint));
        when(hosts.findById(hostId)).thenReturn(Optional.of(details(endpoint, false)), Optional.empty(),
                Optional.of(details(endpoint, false)), Optional.of(details(endpoint, true)));
        assertEquals(SshHostKeyManagement.ProbeRejection.HOST_NOT_FOUND, service.probe(command()));
        assertEquals(SshHostKeyManagement.ProbeRejection.HOST_ALREADY_TRUSTED, service.probe(command()));
        verify(hosts, never()).confirmHostKey(any());
    }

    @Test
    void shouldRejectHostnamePortOrUsernameChangedDuringProbe() throws Exception {
        when(probes.probe(endpoint, timeout)).thenReturn(observation(endpoint));
        for (var changed : List.of(new SshEndpoint("changed.invalid", 22, endpoint.username()),
                new SshEndpoint(endpoint.hostname(), 2222, endpoint.username()),
                new SshEndpoint(endpoint.hostname(), 22, "another-user"))) {
            when(hosts.findById(hostId)).thenReturn(Optional.of(details(endpoint, false)),
                    Optional.of(details(changed, false)));
            assertEquals(SshHostKeyManagement.ProbeRejection.ENDPOINT_CHANGED, service.probe(command()));
        }
        verify(hosts, never()).confirmHostKey(any());
    }

    @Test
    void shouldRejectObservationForDifferentEndpoint() throws Exception {
        when(hosts.findById(hostId)).thenReturn(Optional.of(details(endpoint, false)));
        when(probes.probe(endpoint, timeout)).thenReturn(observation(new SshEndpoint("wrong.invalid", 22, "test-user")));
        var failure = assertThrows(SshHostKeyManagement.ProbeException.class, () -> service.probe(command()));
        assertEquals(SshHostKeyManagement.ProbeFailure.UNEXPECTED, failure.failure());
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        verify(hosts, times(1)).findById(hostId);
        verify(hosts, never()).confirmHostKey(any());
    }

    @Test
    void shouldRejectFullRegistryWithoutEvictingExistingChallengeAndRecoverAfterConsumption() throws Exception {
        stubSuccessfulProbe();
        var first = issue();
        for (int index = 1; index < 256; index++) {
            issue();
        }
        assertEquals(SshHostKeyManagement.ProbeRejection.CAPACITY_EXCEEDED, service.probe(command()));
        when(hosts.confirmHostKey(any())).thenReturn(HostManagement.HostKeyConfirmationResult.CONFIRMED);
        assertEquals(SshHostKeyManagement.ConfirmationResult.CONFIRMED, service.confirm(confirm(first)));
        assertInstanceOf(SshHostKeyManagement.Challenge.class, service.probe(command()));
    }

    @Test
    void shouldPreserveTechnicalFailureCauseAndSuppressedWithoutRetry() throws Exception {
        when(hosts.findById(hostId)).thenReturn(Optional.of(details(endpoint, false)));
        for (var kind : List.of(SshHostKeyProbePort.Failure.TIMEOUT, SshHostKeyProbePort.Failure.UNREACHABLE,
                SshHostKeyProbePort.Failure.UNEXPECTED)) {
            var raw = new IllegalStateException("synthetic-sensitive-marker");
            var internal = new SshHostKeyProbePort.ProbeException(kind, raw);
            var cleanup = new IllegalStateException("synthetic-cleanup-marker");
            internal.addSuppressed(cleanup);
            doThrow(internal).when(probes).probe(endpoint, timeout);
            var failure = assertThrows(SshHostKeyManagement.ProbeException.class, () -> service.probe(command()));
            assertEquals(kind.name(), failure.failure().name());
            assertSame(internal, failure.getCause());
            assertSame(raw, failure.getCause().getCause());
            assertSame(cleanup, failure.getCause().getSuppressed()[0]);
            assertFalse(failure.getMessage().contains("synthetic"));
        }
        verify(probes, times(3)).probe(endpoint, timeout);
        verify(hosts, times(3)).findById(hostId);
    }

    @Test
    void shouldReturnPureCapacityRejectionButKeepDiagnosticsOnAbnormalCapacityFailure() throws Exception {
        when(hosts.findById(hostId)).thenReturn(Optional.of(details(endpoint, false)));
        var pure = new SshHostKeyProbePort.ProbeException(SshHostKeyProbePort.Failure.CAPACITY_EXCEEDED, null);
        when(probes.probe(endpoint, timeout)).thenThrow(pure);
        assertEquals(SshHostKeyManagement.ProbeRejection.CAPACITY_EXCEEDED, service.probe(command()));
        var withCause = new SshHostKeyProbePort.ProbeException(SshHostKeyProbePort.Failure.CAPACITY_EXCEEDED,
                new IllegalStateException("synthetic capacity diagnostic"));
        var withSuppressed = new SshHostKeyProbePort.ProbeException(SshHostKeyProbePort.Failure.CAPACITY_EXCEEDED, null);
        withSuppressed.addSuppressed(new IllegalStateException("synthetic cleanup diagnostic"));
        for (var internal : List.of(withCause, withSuppressed)) {
            doThrow(internal).when(probes).probe(endpoint, timeout);
            var failure = assertThrows(SshHostKeyManagement.ProbeException.class, () -> service.probe(command()));
            assertEquals(SshHostKeyManagement.ProbeFailure.UNEXPECTED, failure.failure());
            assertSame(internal, failure.getCause());
        }
    }

    @Test
    void shouldPropagateProbeInterruptionWithoutSecondLookup() throws Exception {
        when(hosts.findById(hostId)).thenReturn(Optional.of(details(endpoint, false)));
        var interrupted = new InterruptedException("synthetic cancellation");
        when(probes.probe(endpoint, timeout)).thenThrow(interrupted);
        assertSame(interrupted, assertThrows(InterruptedException.class, () -> service.probe(command())));
        verify(hosts, times(1)).findById(hostId);
    }

    @Test
    void shouldPreservePreexistingInterruptAndAvoidAllExternalCalls() {
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> service.probe(command()));
            assertTrue(Thread.currentThread().isInterrupted());
            verifyNoInteractions(hosts, probes);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void shouldStopAfterProbeIfCancellationFlagWasSet() throws Exception {
        when(hosts.findById(hostId)).thenReturn(Optional.of(details(endpoint, false)));
        when(probes.probe(endpoint, timeout)).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return observation(endpoint);
        });
        try {
            assertThrows(InterruptedException.class, () -> service.probe(command()));
            assertTrue(Thread.currentThread().isInterrupted());
            verify(hosts, times(1)).findById(hostId);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void shouldPreserveWronglyAddressedChallengeForItsActualOwner() throws Exception {
        stubSuccessfulProbe();
        var challenge = issue();
        assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION, service.confirm(
                new SshHostKeyManagement.ConfirmCommand(UUID.randomUUID(), hostId, challenge.confirmationId())));
        assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION, service.confirm(
                new SshHostKeyManagement.ConfirmCommand(caller, HostId.newId(), challenge.confirmationId())));
        assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION, service.confirm(
                new SshHostKeyManagement.ConfirmCommand(caller, hostId, UUID.randomUUID())));
        verify(hosts, never()).confirmHostKey(any());
        when(hosts.confirmHostKey(any())).thenReturn(HostManagement.HostKeyConfirmationResult.CONFIRMED);
        assertEquals(SshHostKeyManagement.ConfirmationResult.CONFIRMED, service.confirm(confirm(challenge)));
    }

    @Test
    void shouldMapEveryHostOutcomeAndConsumeChallengeOnBusinessRejection() throws Exception {
        stubSuccessfulProbe();
        for (var saved : HostManagement.HostKeyConfirmationResult.values()) {
            var challenge = issue();
            when(hosts.confirmHostKey(any())).thenReturn(saved);
            assertEquals(saved.name(), service.confirm(confirm(challenge)).name());
            assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION,
                    service.confirm(confirm(challenge)));
        }
        verify(hosts, times(4)).confirmHostKey(any());
    }

    @Test
    void shouldKeepPersistenceFailureAndNeverRestoreConsumedChallengeOrRetry() throws Exception {
        stubSuccessfulProbe();
        var challenge = issue();
        var failure = new IllegalStateException("synthetic persistence diagnostic");
        when(hosts.confirmHostKey(any())).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.confirm(confirm(challenge))));
        assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION,
                service.confirm(confirm(challenge)));
        verify(hosts, times(1)).confirmHostKey(any());
    }

    @Test
    void shouldPropagateLookupFailuresBeforeOrAfterNetworkWithoutWrapping() throws Exception {
        var failure = new IllegalStateException("synthetic query diagnostic");
        when(hosts.findById(hostId)).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.probe(command())));
        verifyNoInteractions(probes);
        doReturn(Optional.of(details(endpoint, false))).doThrow(failure).when(hosts).findById(hostId);
        when(probes.probe(endpoint, timeout)).thenReturn(observation(endpoint));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.probe(command())));
        verify(probes, times(1)).probe(endpoint, timeout);
    }

    @Test
    void shouldAllowOnlyOneConcurrentConfirmationToReachHost() throws Exception {
        stubSuccessfulProbe();
        var challenge = issue();
        when(hosts.confirmHostKey(any())).thenReturn(HostManagement.HostKeyConfirmationResult.CONFIRMED);
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<SshHostKeyManagement.ConfirmationResult>> attempts = new ArrayList<>();
            try {
                for (int index = 0; index < 8; index++) {
                    attempts.add(executor.submit(() -> {
                        ready.countDown();
                        assertTrue(start.await(3, TimeUnit.SECONDS));
                        return service.confirm(confirm(challenge));
                    }));
                }
                assertTrue(ready.await(3, TimeUnit.SECONDS));
                start.countDown();
                int confirmed = 0;
                for (var attempt : attempts) {
                    var result = attempt.get(3, TimeUnit.SECONDS);
                    if (result == SshHostKeyManagement.ConfirmationResult.CONFIRMED) {
                        confirmed++;
                    } else {
                        assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION, result);
                    }
                }
                assertEquals(1, confirmed);
                verify(hosts, times(1)).confirmHostKey(any());
            } finally {
                start.countDown();
                attempts.forEach(attempt -> attempt.cancel(true));
            }
        }
    }

    @Test
    void shouldRejectMissingDependenciesAndCommandsBeforeAccess() {
        assertThrows(NullPointerException.class, () -> new SshHostKeyApplicationService(null, probes));
        assertThrows(NullPointerException.class, () -> new SshHostKeyApplicationService(hosts, null));
        assertThrows(NullPointerException.class, () -> service.probe(null));
        assertThrows(NullPointerException.class, () -> service.confirm(null));
        verifyNoInteractions(hosts, probes);
    }

    @Test
    void shouldKeepConfirmationTokensOutOfOperationalLogs() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(SshHostKeyApplicationService.class);
        Level previous = logger.getLevel();
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try {
            stubSuccessfulProbe();
            var challenge = issue();
            when(hosts.confirmHostKey(any())).thenReturn(HostManagement.HostKeyConfirmationResult.CONFIRMED);
            service.confirm(confirm(challenge));
            assertFalse(appender.list.isEmpty());
            for (var event : appender.list) {
                assertFalse(event.getFormattedMessage().contains(challenge.confirmationId().toString()));
                assertNull(event.getThrowableProxy());
            }
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previous);
            appender.stop();
        }
    }

    private void stubSuccessfulProbe() throws InterruptedException {
        when(hosts.findById(hostId)).thenReturn(Optional.of(details(endpoint, false)));
        when(probes.probe(endpoint, timeout)).thenReturn(observation(endpoint));
    }

    private HostManagement.Details details(SshEndpoint target, boolean trusted) {
        return new HostManagement.Details(hostId, "Test host", target, false, trusted);
    }

    private SshHostKeyProbePort.Observation observation(SshEndpoint target) {
        return new SshHostKeyProbePort.Observation(target, "ssh-ed25519", fingerprint);
    }

    private SshHostKeyManagement.ProbeCommand command() {
        return new SshHostKeyManagement.ProbeCommand(caller, hostId, timeout);
    }

    private SshHostKeyManagement.Challenge issue() throws InterruptedException {
        return assertInstanceOf(SshHostKeyManagement.Challenge.class, service.probe(command()));
    }

    private SshHostKeyManagement.ConfirmCommand confirm(SshHostKeyManagement.Challenge challenge) {
        return new SshHostKeyManagement.ConfirmCommand(caller, hostId, challenge.confirmationId());
    }
}
