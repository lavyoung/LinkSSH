package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

/**
 * 验证终端实际行为与资源边界。
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(15)
class SshTerminalConnectionOwnershipTest {

    @Test
    void onlyTheOriginalSocketCallbackConfirmsNetworkClosure() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport(Duration.ofSeconds(2),
            Duration.ofMillis(150), Duration.ofSeconds(2), Duration.ofSeconds(15), Duration.ofSeconds(10))) {
            f.openAndAttach();
            f.callbackEnabled.set(false);
            SshTerminalStream stream = f.stream();
            CompletableFuture<SshTerminalStreamService.CloseResult> result = stream.close(false);
            verify(f.socket, timeout(1000)).close(any());
            f.service.connectionClosed(f.attachment, mock(WebSocketSession.class));
            assertFalse(result.isDone());
            assertEquals(1, f.registry.size());
            f.service.connectionClosed(f.attachment, f.socket);
            assertNull(result.get(1, TimeUnit.SECONDS).errorId());
            assertEquals(0, f.registry.size());
        }
    }

    @Test
    void returnFromSocketCloseDoesNotReplaceTheClosingCallback() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport(Duration.ofSeconds(2),
            Duration.ofMillis(80), Duration.ofSeconds(2), Duration.ofSeconds(15), Duration.ofSeconds(10))) {
            f.openAndAttach();
            f.callbackEnabled.set(false);
            SshTerminalStreamService.CloseResult failure = f.service.close(f.caller, f.terminal, Duration.ofSeconds(1));
            assertNotNull(failure.errorId());
            assertEquals(1, f.registry.size());
            f.service.connectionClosed(f.attachment, f.socket);
            assertNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
            assertEquals(0, f.registry.size());
        }
    }

    @Test
    void shellCloseFailureStillAttemptsNetworkCloseAndRetainsTheSlot() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            IllegalStateException raw = new IllegalStateException("synthetic shell close");
            doThrow(raw).when(f.terminals).close(any(), any(), any());
            f.openAndAttach();
            assertNotNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
            verify(f.socket).close(any());
            assertEquals(1, f.registry.size());
            doNothing().when(f.terminals).close(any(), any(), any());
            assertNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
            verify(f.socket, times(1)).close(any());
        }
    }

    @Test
    void bothCloseFailuresKeepTheirOriginalCausesAndDoNotFreeCapacity() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport(Duration.ofSeconds(2),
            Duration.ofMillis(80), Duration.ofSeconds(2), Duration.ofSeconds(15), Duration.ofSeconds(10))) {
            IllegalStateException shell = new IllegalStateException("SYNTHETIC_SHELL");
            java.io.IOException socket = new java.io.IOException("SYNTHETIC_SOCKET");
            doThrow(shell).when(f.terminals).close(any(), any(), any());
            doThrow(socket).when(f.socket).close(any());
            f.openAndAttach();
            assertNotNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
            assertTrue(Arrays.asList(shell.getSuppressed()).contains(socket));
            assertEquals(1, f.registry.size());
            verify(f.diagnostics).recordAndGenerateErrorId(same(shell), any(), any());
        }
    }

    @Test
    void staleAttachmentCannotCloseTheCurrentConnection() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            Attachment old = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            f.service.abortAttach(old);
            f.attach();
            f.service.connectionClosed(old, f.socket);
            assertEquals(1, f.registry.size());
            f.input(1, new byte[]{1});
            f.awaitText("INPUT_WRITTEN");
        }
    }

    @Test
    void callbackBeforeActivationRevokesOnlyThatHandshakeCandidate() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            Attachment first = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            f.service.connectionClosed(first, f.socket);
            assertFalse(f.service.attach(first, f.socket));
            Attachment next = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            assertNotSame(first, next);
            assertEquals(1, f.registry.size());
        }
    }
}
