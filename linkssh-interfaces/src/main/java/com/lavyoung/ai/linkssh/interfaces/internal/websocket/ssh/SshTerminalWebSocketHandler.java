package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;

import java.util.List;

/**
 * 只转交协议与原始连接回调，阻塞 SSH 操作由流自己的输入/输出任务执行。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Component
@Profile("desktop-local")
@RequiredArgsConstructor
public final class SshTerminalWebSocketHandler implements WebSocketHandler, SubProtocolCapable {
    private final SshTerminalStreamService streams;
    private final SshTerminalCleanupDiagnostics diagnostics;

    @Override
    public List<String> getSubProtocols() {
        return List.of(SshTerminalHandshakeInterceptor.SUB_PROTOCOL);
    }

    @Override
    public boolean supportsPartialMessages() {
        return false;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) throws Exception {
        Object saved = socket.getAttributes().get(SshTerminalHandshakeInterceptor.ATTACHMENT_ATTRIBUTE);
        if (!(saved instanceof Attachment attachment)) {
            socket.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        try {
            if (SshTerminalHandshakeInterceptor.SUB_PROTOCOL.equals(socket.getAcceptedProtocol())
                && streams.attach(attachment, socket)) return;
        } catch (RuntimeException failure) {
            diagnostics.recordLifecycleFailure(failure);
        }
        streams.abortAttach(attachment);
        socket.close(CloseStatus.POLICY_VIOLATION);
    }

    @Override
    public void handleMessage(WebSocketSession socket, WebSocketMessage<?> message) throws Exception {
        Object saved = socket.getAttributes().get(SshTerminalHandshakeInterceptor.ATTACHMENT_ATTRIBUTE);
        if (!(saved instanceof Attachment attachment)) {
            socket.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        try {
            streams.message(attachment, socket, message);
        } catch (RuntimeException failure) {
            streams.failed(attachment, socket, failure);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession socket, Throwable failure) throws Exception {
        Object saved = socket.getAttributes().get(SshTerminalHandshakeInterceptor.ATTACHMENT_ATTRIBUTE);
        if (saved instanceof Attachment attachment) streams.failed(attachment, socket, failure);
        else diagnostics.recordLifecycleFailure(failure);
        socket.close(CloseStatus.SERVER_ERROR);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        Object saved = socket.getAttributes().get(SshTerminalHandshakeInterceptor.ATTACHMENT_ATTRIBUTE);
        if (saved instanceof Attachment attachment) streams.connectionClosed(attachment, socket);
    }
}
