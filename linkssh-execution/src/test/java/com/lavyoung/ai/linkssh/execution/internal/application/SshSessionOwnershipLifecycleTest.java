package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshSessionManagement.ConnectCommand;
import com.lavyoung.ai.linkssh.execution.SshSessionStatus;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.host.*;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 验证实际连接用例的归属隔离、并发计额和清理失败恢复，不访问真实凭据。
 */
class SshSessionOwnershipLifecycleTest {
    private final UUID caller = UUID.randomUUID();
    private final UUID foreign = UUID.randomUUID();
    private final HostId hostId = HostId.newId();
    private final SshSessionId id = SshSessionId.newId();
    private final Duration timeout = Duration.ofSeconds(5);
    private final HostManagement hosts = mock(HostManagement.class);
    private final SshSessionPort port = mock(SshSessionPort.class);
    private final SshSessionApplicationService service = new SshSessionApplicationService(hosts, port, 1, timeout);
    private final SshConnectionTarget target = new SshConnectionTarget(hostId, "session.example.com", 22, "test",
        new CredentialReference(UUID.randomUUID()),
        new SshHostKeyFingerprint("SHA256:AbCdEf0123456789012345678901234567890123456"));

    @Test
    void shouldRejectForeignQueryAndDisconnectBeforeAdapterAccess() {
        ready();
        service.connect(command(id));
        clearInvocations(hosts, port);
        assertTrue(service.findStatus(foreign, id).isEmpty());
        service.disconnect(foreign, id, timeout);
        verifyNoInteractions(hosts, port);
        when(port.findStatus(id)).thenReturn(Optional.of(SshSessionStatus.CONNECTED));
        assertEquals(Optional.of(SshSessionStatus.CONNECTED), service.findStatus(caller, id));
    }

    @Test
    void shouldNotOverwriteOwnershipOrOpenWhenCapacityIsFull() {
        ready();
        service.connect(command(id));
        assertBusy(service.connect(new ConnectCommand(foreign, id, hostId, timeout, timeout)));
        assertBusy(service.connect(command(id)));
        assertBusy(service.connect(command(SshSessionId.newId())));
        verify(port, times(1)).connect(any(), any(), any(), any());
        verify(port, never()).disconnect(any(), any());
    }

    @Test
    void shouldReleaseCapacityOnlyAfterSuccessfulResourceClose() {
        ready();
        service.connect(command(id));
        doAnswer(invocation -> {
            assertBusy(service.connect(command(SshSessionId.newId())));
            return null;
        }).when(port).disconnect(id, timeout);
        service.disconnect(caller, id, timeout);
        assertInstanceOf(SshConnectionResult.Connected.class,
            service.connect(command(SshSessionId.newId())).orElseThrow());
    }

    @Test
    void shouldRetainOwnershipWhenCloseFailsAndAllowOnlyOwnerToRetry() {
        ready();
        service.connect(command(id));
        var failure = new IllegalStateException("Simulated close failure");
        doThrow(failure).doNothing().when(port).disconnect(id, timeout);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.disconnect(caller, id, timeout)));
        assertBusy(service.connect(command(SshSessionId.newId())));
        service.disconnect(foreign, id, timeout);
        service.disconnect(caller, id, timeout);
        service.disconnect(caller, id, timeout);
        verify(port, times(2)).disconnect(id, timeout);
        assertInstanceOf(SshConnectionResult.Connected.class,
            service.connect(command(SshSessionId.newId())).orElseThrow());
    }

    @Test
    void shouldKeepPrimaryAndSuppressedCleanupFailures() {
        ready();
        var primary = new IllegalStateException("Simulated connect failure");
        var cleanup = new IllegalStateException("Simulated close failure");
        when(port.connect(id, target, timeout, timeout)).thenThrow(primary);
        doThrow(cleanup).when(port).disconnect(id, timeout);
        assertSame(primary, assertThrows(IllegalStateException.class, () -> service.connect(command(id))));
        assertArrayEquals(new Throwable[]{cleanup}, primary.getSuppressed());
        assertBusy(service.connect(command(SshSessionId.newId())));
    }

    @Test
    void shouldNotSuppressAnExceptionOntoItself() {
        ready();
        var failure = new IllegalStateException("Simulated shared failure");
        when(port.connect(id, target, timeout, timeout)).thenThrow(failure);
        doThrow(failure).when(port).disconnect(id, timeout);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.connect(command(id))));
        assertEquals(0, failure.getSuppressed().length);
    }

    @Test
    void shouldNotReleaseCapacityOnTerminalStateCleanupFailure() {
        ready();
        service.connect(command(id));
        when(port.findStatus(id)).thenReturn(Optional.of(SshSessionStatus.DISCONNECTED));
        doThrow(new IllegalStateException("Simulated close failure")).doNothing().when(port).disconnect(id, timeout);
        assertThrows(IllegalStateException.class, () -> service.findStatus(caller, id));
        assertBusy(service.connect(command(SshSessionId.newId())));
        assertTrue(service.findStatus(caller, id).isEmpty());
        assertInstanceOf(SshConnectionResult.Connected.class,
            service.connect(command(SshSessionId.newId())).orElseThrow());
    }

    @Test
    void shouldCountConnectingSessionAndSerializeDisconnect() throws Exception {
        ready();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(port.connect(id, target, timeout, timeout)).thenAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return new SshConnectionResult.Connected(id);
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var connected = executor.submit(() -> service.connect(command(id)));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertBusy(service.connect(command(SshSessionId.newId())));
                var closed = executor.submit(() -> service.disconnect(caller, id, timeout));
                release.countDown();
                assertInstanceOf(SshConnectionResult.Connected.class, connected.get(5, TimeUnit.SECONDS).orElseThrow());
                closed.get(5, TimeUnit.SECONDS);
                verify(port).disconnect(id, timeout);
                assertTrue(service.findStatus(caller, id).isEmpty());
            } finally {
                release.countDown();
            }
        }
    }

    private ConnectCommand command(SshSessionId sessionId) {
        return new ConnectCommand(caller, sessionId, hostId, timeout, timeout);
    }

    private void ready() {
        when(hosts.prepareConnection(hostId)).thenReturn(Optional.of(new HostManagement.Ready(target)));
        when(port.connect(any(), eq(target), eq(timeout), eq(timeout)))
            .thenAnswer(invocation -> new SshConnectionResult.Connected(invocation.getArgument(0)));
    }

    private static void assertBusy(Optional<SshConnectionResult> result) {
        assertInstanceOf(SshConnectionResult.Busy.class, result.orElseThrow());
    }
}
