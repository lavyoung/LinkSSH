package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 验证终端实际行为与资源边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(15)
class SshTerminalWebSocketHandlerTest {

    @Test
    void readyIsPublishedOnlyAfterTheRealTasksStart() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            f.attachment = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            new SshTerminalWebSocketHandler(f.service, f.diagnostics).afterConnectionEstablished(f.socket);
            assertTrue(f.awaitText("READY").contains(f.attachment.connectionId().toString()));
            assertTrue(f.io.getActiveCount() >= 1);
        }
    }

    @Test
    void wrongSubprotocolRevokesTheCandidateBeforeActivation() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            f.attachment = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            when(f.socket.getAcceptedProtocol()).thenReturn("LINKSSH.TERMINAL.V1");
            new SshTerminalWebSocketHandler(f.service, f.diagnostics).afterConnectionEstablished(f.socket);
            verify(f.socket).close(CloseStatus.POLICY_VIOLATION);
            assertTrue(f.service.beginAttach(f.caller, f.terminal).isPresent());
            verify(f.socket, never()).sendMessage(any());
        }
    }

    @Test
    void missingAttachmentRejectsTheConnection() throws Exception {
        SshTerminalStreamService service = mock(SshTerminalStreamService.class);
        SshTerminalCleanupDiagnostics diagnostics = mock(SshTerminalCleanupDiagnostics.class);
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.getAttributes()).thenReturn(Map.of());
        SshTerminalWebSocketHandler handler = new SshTerminalWebSocketHandler(service, diagnostics);
        assertEquals(List.of("linkssh.terminal.v1"), handler.getSubProtocols());
        assertFalse(handler.supportsPartialMessages());
        handler.afterConnectionEstablished(socket);
        handler.handleMessage(socket, new TextMessage("{}"));
        verify(socket, times(2)).close(CloseStatus.POLICY_VIOLATION);
        verifyNoInteractions(service, diagnostics);
    }

    @Test
    void invalidDataClosesTheOwnedFlowWithOneSanitizedDiagnostic() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            SshTerminalWebSocketHandler handler = new SshTerminalWebSocketHandler(f.service, f.diagnostics);
            handler.handleMessage(f.socket, new TextMessage("{\"secret\":\"SYNTHETIC_PRIVATE_MESSAGE\"}"));
            await().atMost(Duration.ofSeconds(2)).until(() -> f.registry.size() == 0);
            verify(f.socket).close(CloseStatus.POLICY_VIOLATION);
            verify(f.diagnostics, times(1)).recordTransferFailure(any(), any());
            assertFalse(f.text.toString().contains("SYNTHETIC_PRIVATE_MESSAGE"));
        }
    }

    @Test
    void transportErrorAndClosingCallbackShareTheOriginalCleanup() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            SshTerminalWebSocketHandler handler = new SshTerminalWebSocketHandler(f.service, f.diagnostics);
            handler.handleTransportError(f.socket, new java.io.IOException("SYNTHETIC_PRIVATE_MESSAGE"));
            handler.afterConnectionClosed(f.socket, CloseStatus.SERVER_ERROR);
            await().atMost(Duration.ofSeconds(2)).until(() -> f.registry.size() == 0);
            verify(f.diagnostics, times(1)).recordTransferFailure(any(), any());
            verify(f.terminals, times(1)).close(any(), any(), any());
        }
    }
}
