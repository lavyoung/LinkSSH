package com.lavyoung.ai.linkssh.session;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.env.MockEnvironment;

import java.io.*;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证就绪协议及发布失败；使用独立缓冲区，不写真实 stdout 或读取真实 stdin。 */
class LinkSshLocalApiReadySignalTest {

    @Test
    void shouldEncodeExactBigEndianFrameIncludingUnsignedPortRange() throws Exception {
        for (int port : new int[] {1, 8081, 32768, 65535}) {
            var owner = owner(port, "127.0.0.1");
            var output = new TrackingOutput();
            var signal = signal(owner, output);
            signal.onApplicationEvent(event(owner));
            assertEquals(7, output.size());
            var frame = new DataInputStream(new ByteArrayInputStream(output.toByteArray()));
            assertEquals(0x4C535244, frame.readInt());
            assertEquals(1, frame.readUnsignedByte());
            assertEquals(port, frame.readUnsignedShort());
            assertEquals(-1, frame.read());
            assertEquals(1, output.flushes);
            assertFalse(output.closed);
        }
    }

    @Test
    void shouldIgnoreForeignContextWithoutConsumingOwnPublication() {
        var owner = owner(8081, "127.0.0.1");
        var output = new TrackingOutput();
        var signal = signal(owner, output);
        signal.onApplicationEvent(event(mock(ConfigurableApplicationContext.class)));
        assertEquals(0, output.size());
        verify(owner, never()).getWebServer();
        signal.onApplicationEvent(event(owner));
        assertEquals(7, output.size());
    }

    @Test
    void shouldPublishOnlyOnceForRepeatedEvents() {
        var owner = owner(8081, "127.0.0.1");
        var output = new TrackingOutput();
        var signal = signal(owner, output);
        signal.onApplicationEvent(event(owner));
        signal.onApplicationEvent(event(owner));
        assertEquals(7, output.size());
        assertEquals(1, output.flushes);
    }

    @Test
    void shouldPublishOnlyOneFrameForConcurrentEvents() throws Exception {
        var owner = owner(8081, "127.0.0.1");
        var output = new TrackingOutput();
        var signal = signal(owner, output);
        var ready = event(owner);
        try (var executor = Executors.newFixedThreadPool(4)) {
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            for (int index = 0; index < 32; index++) {
                tasks.add(executor.submit(() -> signal.onApplicationEvent(ready)));
            }
            for (var task : tasks) {
                task.get(5, TimeUnit.SECONDS);
            }
        }
        assertEquals(7, output.size());
        assertEquals(1, output.flushes);
    }

    @Test
    void shouldRejectNonServletContextBeforeWriting() {
        var owner = mock(ConfigurableApplicationContext.class);
        var output = new TrackingOutput();
        assertThrows(IllegalStateException.class, () -> signal(owner, output).onApplicationEvent(event(owner)));
        assertEquals(0, output.size());
    }

    @Test
    void shouldRejectMissingOrNonIpv4LoopbackConfiguration() {
        for (String address : new String[] {null, "0.0.0.0", "::1", "localhost"}) {
            var owner = owner(8081, address);
            var output = new TrackingOutput();
            assertThrows(IllegalStateException.class, () -> signal(owner, output).onApplicationEvent(event(owner)));
            assertEquals(0, output.size());
        }
    }

    @Test
    void shouldRejectMissingServerOrInvalidPortBeforeWriting() {
        for (int port : new int[] {-1, 0, 65536}) {
            var owner = owner(port, "127.0.0.1");
            var output = new TrackingOutput();
            assertThrows(IllegalStateException.class, () -> signal(owner, output).onApplicationEvent(event(owner)));
            assertEquals(0, output.size());
        }
        var owner = owner(8081, "127.0.0.1");
        when(owner.getWebServer()).thenReturn(null);
        var output = new TrackingOutput();
        assertThrows(IllegalStateException.class, () -> signal(owner, output).onApplicationEvent(event(owner)));
        assertEquals(0, output.size());
    }

    @Test
    void shouldPreserveOriginalWriteFailureAndNeverReplayPartialFrame() {
        for (int limit : new int[] {0, 1, 4, 5, 6}) {
            var owner = owner(8081, "127.0.0.1");
            var original = new IOException("synthetic write failure");
            var output = new FailingOutput(limit, original, false);
            var signal = signal(owner, output);
            var failure = assertThrows(UncheckedIOException.class, () -> signal.onApplicationEvent(event(owner)));
            assertSame(original, failure.getCause());
            assertEquals(limit, output.bytes.size());
            signal.onApplicationEvent(event(owner));
            assertEquals(limit, output.bytes.size());
            assertEquals(0, output.flushes);
            assertFalse(output.closed);
        }
    }

    @Test
    void shouldPreserveFlushFailureWithoutClosingOrReplayingOutput() {
        var owner = owner(8081, "127.0.0.1");
        var original = new IOException("synthetic flush failure");
        var output = new FailingOutput(7, original, true);
        var signal = signal(owner, output);
        var failure = assertThrows(UncheckedIOException.class, () -> signal.onApplicationEvent(event(owner)));
        assertSame(original, failure.getCause());
        assertEquals(7, output.bytes.size());
        signal.onApplicationEvent(event(owner));
        assertEquals(7, output.bytes.size());
        assertEquals(1, output.flushes);
        assertFalse(output.closed);
    }

    @Test
    void shouldRequireSessionOwnerAndOutput() {
        var owner = owner(8081, "127.0.0.1");
        var session = mock(LinkSshLocalApiSession.class);
        assertThrows(NullPointerException.class, () -> new LinkSshLocalApiReadySignal(null, owner, new TrackingOutput()));
        assertThrows(NullPointerException.class, () -> new LinkSshLocalApiReadySignal(session, null, new TrackingOutput()));
        assertThrows(NullPointerException.class, () -> new LinkSshLocalApiReadySignal(session, owner, null));
    }

    private static LinkSshLocalApiReadySignal signal(ConfigurableApplicationContext owner, OutputStream output) {
        return new LinkSshLocalApiReadySignal(mock(LinkSshLocalApiSession.class), owner, output);
    }

    private static ServletWebServerApplicationContext owner(int port, String address) {
        var context = mock(ServletWebServerApplicationContext.class);
        var environment = new MockEnvironment();
        if (address != null) {
            environment.setProperty("server.address", address);
        }
        when(context.getEnvironment()).thenReturn(environment);
        var server = mock(WebServer.class);
        when(server.getPort()).thenReturn(port);
        when(context.getWebServer()).thenReturn(server);
        return context;
    }

    private static ApplicationReadyEvent event(ConfigurableApplicationContext owner) {
        var event = mock(ApplicationReadyEvent.class);
        when(event.getApplicationContext()).thenReturn(owner);
        return event;
    }

    private static final class TrackingOutput extends ByteArrayOutputStream {
        private int flushes;
        private boolean closed;

        @Override
        public void flush() {
            flushes++;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static final class FailingOutput extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final int limit;
        private final IOException failure;
        private final boolean failFlush;
        private int flushes;
        private boolean closed;

        private FailingOutput(int limit, IOException failure, boolean failFlush) {
            this.limit = limit;
            this.failure = failure;
            this.failFlush = failFlush;
        }

        @Override
        public void write(int value) throws IOException {
            if (bytes.size() == limit) {
                throw failure;
            }
            bytes.write(value);
        }

        @Override
        public void flush() throws IOException {
            flushes++;
            if (failFlush) {
                throw failure;
            }
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
