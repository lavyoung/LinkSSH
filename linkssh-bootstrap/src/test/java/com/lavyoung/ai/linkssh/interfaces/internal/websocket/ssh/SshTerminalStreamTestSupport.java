package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.*;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.*;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 运行层测试共用的真实执行器与有界合成 I/O，不访问用户主机或凭据。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStreamTestSupport implements AutoCloseable {
    final UUID caller = UUID.randomUUID();
    final SshSessionId parent = SshSessionId.newId();
    final SshTerminalId terminal = SshTerminalId.newId();
    final SshTerminalManagement terminals = mock(SshTerminalManagement.class);
    final CallerSessionValidity sessions = mock(CallerSessionValidity.class);
    final SshTerminalCleanupDiagnostics diagnostics = mock(SshTerminalCleanupDiagnostics.class);
    final SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(2);
    final ThreadPoolTaskExecutor io = executor(4);
    final ThreadPoolTaskExecutor cleanup = executor(2);
    final AtomicBoolean active = new AtomicBoolean(true);
    final AtomicBoolean eof = new AtomicBoolean();
    final AtomicBoolean callbackEnabled = new AtomicBoolean(true);
    final AtomicReference<byte[]> written = new AtomicReference<>();
    final AtomicReference<SshTerminalSize> resized = new AtomicReference<>();
    final BlockingQueue<byte[]> output = new ArrayBlockingQueue<>(8);
    final BlockingQueue<String> text = new ArrayBlockingQueue<>(32);
    final BlockingQueue<BinaryMessage> binary = new ArrayBlockingQueue<>(8);
    final List<Long> readOffsets = new CopyOnWriteArrayList<>();
    final WebSocketSession socket = mock(WebSocketSession.class);
    final SshTerminalStreamProperties properties;
    final SshTerminalStreamService service;
    SshTerminalStream.Attachment attachment;

    SshTerminalStreamTestSupport() throws Exception {
        this(Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(2),
            Duration.ofSeconds(15), Duration.ofSeconds(10));
    }

    SshTerminalStreamTestSupport(Duration attach, Duration shutdown, Duration ack, Duration ping, Duration pong)
        throws Exception {
        properties = new SshTerminalStreamProperties(attach, Duration.ofMillis(10), shutdown, ack,
            Duration.ofSeconds(1), Duration.ofMillis(10), ping, pong, Duration.ofSeconds(1));
        when(sessions.isActive(any())).thenAnswer(call -> {
            assertFalse(Thread.holdsLock(registry), "External identity checks must run outside registry lock");
            return caller.equals(call.getArgument(0)) && active.get();
        });
        service = new SshTerminalStreamService(terminals, sessions, registry, properties, io, cleanup,
            new SshTerminalClientControlCodec(JsonMapper.builder().build()),
            new SshTerminalServerControlCodec(JsonMapper.builder().build()), diagnostics);
        service.started();
        when(socket.isOpen()).thenReturn(true);
        when(socket.getId()).thenReturn(UUID.randomUUID().toString());
        when(socket.getAcceptedProtocol()).thenReturn(SshTerminalHandshakeInterceptor.SUB_PROTOCOL);
        when(socket.getAttributes()).thenAnswer(call -> attachment == null ? Map.of()
            : Map.of(SshTerminalHandshakeInterceptor.ATTACHMENT_ATTRIBUTE, attachment));
        doAnswer(call -> {
            WebSocketMessage<?> message = call.getArgument(0);
            if (message instanceof TextMessage control) assertTrue(text.offer(control.getPayload()));
            else if (message instanceof BinaryMessage bytes) {
                ByteBuffer duplicate = bytes.getPayload().duplicate();
                byte[] copy = new byte[duplicate.remaining()];
                duplicate.get(copy);
                assertTrue(binary.offer(new BinaryMessage(copy)));
            }
            return null;
        }).when(socket).sendMessage(any());
        doAnswer(call -> {
            if (callbackEnabled.get() && attachment != null) service.connectionClosed(attachment, socket);
            return null;
        }).when(socket).close(any());
        when(terminals.open(any())).thenAnswer(call -> {
            assertFalse(Thread.holdsLock(registry));
            OpenCommand command = call.getArgument(0);
            return new Opened(terminal, command.sessionId(), command.size());
        });
        when(terminals.write(any(), any(), any(), any())).thenAnswer(call -> {
            SshTerminalData data = call.getArgument(2);
            byte[] copy = new byte[data.size()];
            data.copyTo(copy, 0);
            written.set(copy);
            return WriteResult.WRITTEN;
        });
        when(terminals.resize(any(), any(), any(), any())).thenAnswer(call -> {
            resized.set(call.getArgument(2));
            return ResizeResult.RESIZED;
        });
        when(terminals.read(any(), any(), anyLong(), anyInt(), any())).thenAnswer(call -> {
            long offset = call.getArgument(2);
            if (readOffsets.isEmpty() || readOffsets.getLast() != offset) readOffsets.add(offset);
            byte[] bytes = output.poll(10, TimeUnit.MILLISECONDS);
            if (bytes == null) return eof.get() ? ReadState.END_OF_STREAM : ReadState.IDLE;
            return new Output(offset, offset + bytes.length, SshTerminalData.copyOf(bytes, 0, bytes.length));
        });
        when(diagnostics.recordAndGenerateErrorId(any(), any(), any())).thenAnswer(call -> UUID.randomUUID());
        when(diagnostics.recordTransferFailure(any(), any())).thenAnswer(call -> UUID.randomUUID());
    }

    OpenCommand command() {
        return new OpenCommand(caller, parent, new SshTerminalSize(80, 24), Duration.ofSeconds(1));
    }

    Opened open() throws Exception {
        return assertInstanceOf(Opened.class, service.open(command()));
    }

    SshTerminalStream stream() {
        return registry.find(caller, terminal).orElseThrow();
    }

    SshTerminalStream.Attachment attach() throws Exception {
        attachment = service.beginAttach(caller, terminal).orElseThrow();
        assertTrue(service.attach(attachment, socket));
        awaitText("READY");
        return attachment;
    }

    void openAndAttach() throws Exception {
        open();
        attach();
    }

    void input(long sequence, byte[] bytes) {
        try (SshTerminalData data = SshTerminalData.copyOf(bytes, 0, bytes.length)) {
            service.message(attachment, socket, new BinaryMessage(
                SshTerminalBinaryCodec.encode(SshTerminalBinaryCodec.Kind.INPUT, sequence, data)));
        }
    }

    void control(String payload) {
        service.message(attachment, socket, new TextMessage(payload));
    }

    String awaitText(String type) throws Exception {
        long started = System.nanoTime();
        while (System.nanoTime() - started < TimeUnit.SECONDS.toNanos(3)) {
            String message = text.poll(50, TimeUnit.MILLISECONDS);
            if (message != null && message.contains("\"type\":\"" + type + "\"")) return message;
        }
        throw new AssertionError("Missing control " + type);
    }

    BinaryMessage awaitOutput() throws Exception {
        BinaryMessage message = binary.poll(3, TimeUnit.SECONDS);
        assertNotNull(message);
        return message;
    }

    @Override
    public void close() {
        callbackEnabled.set(true);
        service.stopping();
        service.stop();
        io.destroy();
        cleanup.destroy();
    }

    static ThreadPoolTaskExecutor executor(int capacity) {
        ThreadPoolTaskExecutor result = new ThreadPoolTaskExecutor();
        result.setCorePoolSize(0);
        result.setMaxPoolSize(capacity);
        result.setQueueCapacity(0);
        result.setVirtualThreads(true);
        result.initialize();
        return result;
    }
}

