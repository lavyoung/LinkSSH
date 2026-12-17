package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshConnectionFailure;
import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshSessionManagement.ConnectCommand;
import com.lavyoung.ai.linkssh.execution.SshSessionStatus;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证 Lombok 构造器和主机配置到 SSH 会话端口的应用编排。
 *
 * <p>只依赖 Host 公开契约与内部出站端口，不启动 Spring 或网络客户端。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SshSessionApplicationServiceTest {

    private final HostManagement hosts = mock(HostManagement.class);
    private final SshSessionPort sessions = mock(SshSessionPort.class);
    private final SshSessionApplicationService service = new SshSessionApplicationService(hosts, sessions);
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
    void shouldRejectNullDependenciesInGeneratedConstructor() {
        assertThrows(NullPointerException.class, () -> new SshSessionApplicationService(null, sessions));
        assertThrows(NullPointerException.class, () -> new SshSessionApplicationService(hosts, null));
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
        assertThrows(NullPointerException.class, () -> service.disconnect(null, connectTimeout));
        assertThrows(NullPointerException.class, () -> service.disconnect(sessionId, null));
        assertThrows(IllegalArgumentException.class, () -> service.disconnect(sessionId, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> service.disconnect(sessionId, Duration.ofSeconds(-1)));
        assertThrows(NullPointerException.class, () -> service.findStatus(null));
        verifyNoInteractions(hosts, sessions);
    }

    @Test
    void shouldDelegateRepeatedDisconnectWithoutLookingUpHost() {
        service.disconnect(sessionId, connectTimeout);
        service.disconnect(sessionId, connectTimeout);
        verify(sessions, times(2)).disconnect(sessionId, connectTimeout);
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldPropagateDisconnectFailure() {
        var failure = new IllegalStateException("Simulated disconnect failure");
        doThrow(failure).when(sessions).disconnect(sessionId, connectTimeout);
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> service.disconnect(sessionId, connectTimeout)));
    }

    @ParameterizedTest
    @EnumSource(SshSessionStatus.class)
    void shouldReturnCurrentStatusWithoutLookingUpHost(SshSessionStatus status) {
        when(sessions.findStatus(sessionId)).thenReturn(Optional.of(status));
        assertEquals(Optional.of(status), service.findStatus(sessionId));
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldReturnEmptyForUnregisteredSession() {
        when(sessions.findStatus(sessionId)).thenReturn(Optional.empty());
        assertFalse(service.findStatus(sessionId).isPresent());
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

    private ConnectCommand command() {
        return new ConnectCommand(sessionId, hostId, connectTimeout, authenticationTimeout);
    }

    private SshConnectionTarget target() {
        return savedTarget;
    }
}
