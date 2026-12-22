package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshConnectionFailure;
import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshSessionManagement.ConnectCommand;
import com.lavyoung.ai.linkssh.execution.SshSessionStatus;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.host.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证可信调用者的连接编排、关闭预算及状态清理。
 *
 * <p>只依赖 Host 公开契约与内部出站端口，不启动 Spring 或网络客户端。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SshSessionApplicationServiceTest {

    private final UUID caller = UUID.randomUUID();
    private final HostManagement hosts = mock(HostManagement.class);
    private final SshSessionPort sessions = mock(SshSessionPort.class);
    private final SshSessionApplicationService service = new SshSessionApplicationService(hosts, sessions, 2, Duration.ofSeconds(5));
    private final SshSessionId sessionId = SshSessionId.newId();
    private final HostId hostId = HostId.newId();
    private final Duration connectTimeout = Duration.ofSeconds(3);
    private final Duration authenticationTimeout = Duration.ofSeconds(7);
    private final SshConnectionTarget savedTarget = new SshConnectionTarget(
        hostId, "saved.example.com", 2222, "deploy",
        new CredentialReference(UUID.randomUUID()),
        new SshHostKeyFingerprint("SHA256:AbCdEf0123456789012345678901234567890123456")
    );

    @Test
    void shouldRejectNullDependencies() {
        assertThrows(NullPointerException.class, () -> new SshSessionApplicationService(null, sessions, 2, Duration.ofSeconds(5)));
        assertThrows(NullPointerException.class, () -> new SshSessionApplicationService(hosts, null, 2, Duration.ofSeconds(5)));
        verifyNoInteractions(hosts, sessions);
    }

    @Test
    void shouldNotConnectWhenHostDoesNotExist() {
        when(hosts.prepareConnection(hostId)).thenReturn(Optional.empty());
        assertTrue(service.connect(command()).isEmpty());
        verify(hosts).prepareConnection(hostId);
        verifyNoInteractions(sessions);
    }

    @Test
    void shouldConnectWithSavedConfigurationAndPreserveResult() {
        when(hosts.prepareConnection(hostId)).thenReturn(Optional.of(new HostManagement.Ready(savedTarget)));
        var connected = new SshConnectionResult.Connected(sessionId);
        when(sessions.connect(sessionId, target(), connectTimeout, authenticationTimeout)).thenReturn(connected);

        assertSame(connected, service.connect(command()).orElseThrow());
        var order = inOrder(hosts, sessions);
        order.verify(hosts).prepareConnection(hostId);
        order.verify(sessions).connect(sessionId, target(), connectTimeout, authenticationTimeout);
        verifyNoMoreInteractions(hosts, sessions);
    }

    @ParameterizedTest
    @EnumSource(SshConnectionFailure.class)
    void shouldPreserveEachStableConnectionFailure(SshConnectionFailure reason) {
        when(hosts.prepareConnection(hostId)).thenReturn(Optional.of(new HostManagement.Ready(savedTarget)));
        var failed = new SshConnectionResult.Failed(sessionId, reason);
        when(sessions.connect(sessionId, target(), connectTimeout, authenticationTimeout)).thenReturn(failed);
        assertSame(failed, service.connect(command()).orElseThrow());
    }

    @Test
    void shouldPropagateHostLookupFailureWithoutOpeningConnection() {
        var failure = new IllegalStateException("Simulated lookup failure");
        when(hosts.prepareConnection(hostId)).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.connect(command())));
        verifyNoInteractions(sessions);
    }

    @Test
    void shouldPropagateUnexpectedPortFailure() {
        when(hosts.prepareConnection(hostId)).thenReturn(Optional.of(new HostManagement.Ready(savedTarget)));
        var failure = new IllegalStateException("Simulated session port failure");
        when(sessions.connect(sessionId, target(), connectTimeout, authenticationTimeout)).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.connect(command())));
    }

    @Test
    void shouldRejectInvalidInputsBeforeAccessingDependencies() {
        assertThrows(NullPointerException.class, () -> service.connect(null));
        assertThrows(NullPointerException.class, () -> service.disconnect(null, sessionId, connectTimeout));
        assertThrows(NullPointerException.class, () -> service.disconnect(caller, null, connectTimeout));
        assertThrows(NullPointerException.class, () -> service.disconnect(caller, sessionId, null));
        assertThrows(IllegalArgumentException.class, () -> service.disconnect(caller, sessionId, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> service.disconnect(caller, sessionId, Duration.ofSeconds(-1)));
        assertThrows(NullPointerException.class, () -> service.findStatus(caller, null));
        assertThrows(NullPointerException.class, () -> service.findStatus(null, sessionId));
        verifyNoInteractions(hosts, sessions);
    }

    @Test
    void shouldDelegateOwnedDisconnectOnlyOnce() {
        connectOwnedSession();
        org.mockito.Mockito.clearInvocations(hosts, sessions);
        service.disconnect(caller, sessionId, connectTimeout);
        service.disconnect(caller, sessionId, connectTimeout);
        verify(sessions).disconnect(sessionId, connectTimeout);
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldPropagateDisconnectFailure() {
        connectOwnedSession();
        var failure = new IllegalStateException("Simulated disconnect failure");
        doThrow(failure).when(sessions).disconnect(sessionId, connectTimeout);
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> service.disconnect(caller, sessionId, connectTimeout)));
    }

    @ParameterizedTest
    @EnumSource(SshSessionStatus.class)
    void shouldReturnCurrentStatusWithoutLookingUpHost(SshSessionStatus status) {
        connectOwnedSession();
        org.mockito.Mockito.clearInvocations(hosts, sessions);
        when(sessions.findStatus(sessionId)).thenReturn(Optional.of(status));
        assertEquals(status == SshSessionStatus.DISCONNECTED || status == SshSessionStatus.FAILED
            ? Optional.empty() : Optional.of(status), service.findStatus(caller, sessionId));
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldReturnEmptyForUnregisteredSession() {
        assertFalse(service.findStatus(caller, sessionId).isPresent());
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldReturnMissingRequirementsWithoutAccessingSshPort() {
        for (var pending : new HostManagement.Pending[] {
            new HostManagement.Pending(true, true), new HostManagement.Pending(true, false),
            new HostManagement.Pending(false, true)
        }) {
            when(hosts.prepareConnection(hostId)).thenReturn(Optional.of(pending));
            var result = org.junit.jupiter.api.Assertions.assertInstanceOf(
                SshConnectionResult.ConfigurationRequired.class, service.connect(command()).orElseThrow());
            assertEquals(pending.credentialRequired(), result.credentialRequired());
            assertEquals(pending.hostKeyTrustRequired(), result.hostKeyTrustRequired());
            verifyNoInteractions(sessions);
        }
    }

    private void connectOwnedSession() {
        when(hosts.prepareConnection(hostId)).thenReturn(Optional.of(new HostManagement.Ready(savedTarget)));
        when(sessions.connect(sessionId, target(), connectTimeout, authenticationTimeout))
            .thenReturn(new SshConnectionResult.Connected(sessionId));
        service.connect(command());
    }

    private ConnectCommand command() {
        return new ConnectCommand(caller, sessionId, hostId, connectTimeout, authenticationTimeout);
    }

    private SshConnectionTarget target() {
        return savedTarget;
    }
}
