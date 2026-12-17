package com.lavyoung.ai.linkssh.session;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.MockedConstruction;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** 验证调用方等待上限、取消及结果交付竞争；测试流和令牌均为合成数据。 */
@Timeout(10)
class LinkSshLocalApiSessionInputTimeoutTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T08:00:00Z"), ZoneOffset.UTC);
    private static final Duration LIFETIME = Duration.ofMinutes(5);

    @Test
    void shouldDeliverUsableSessionWithinBudget() throws Exception {
        byte[] frame = frame();
        byte[] token = Arrays.copyOfRange(frame, 5, 37);
        try (var session = LinkSshLocalApiSessionInput.readWithin(
                new ByteArrayInputStream(frame), LIFETIME, CLOCK, Duration.ofSeconds(2))) {
            assertTrue(session.authenticate(token).isPresent());
        } finally {
            Arrays.fill(token, (byte) 0);
            Arrays.fill(frame, (byte) 0);
        }
    }

    @Test
    void shouldTimeoutAndCloseRealLateSessionEvenWhenInputIgnoresInterruption() throws Exception {
        var input = new BlockingInput();
        var future = new CompletableFuture<LinkSshLocalApiSession>();
        var created = new AtomicReference<LinkSshLocalApiSession>();
        try (var construction = captureFuture(future, created, false)) {
            var timeout = assertThrows(SocketTimeoutException.class, () ->
                    LinkSshLocalApiSessionInput.readWithin(input, LIFETIME, CLOCK, Duration.ofMillis(150)));
            assertInstanceOf(TimeoutException.class, timeout.getCause());
            assertTrue(input.started.await(2, TimeUnit.SECONDS));
            assertTrue(input.interrupted.await(2, TimeUnit.SECONDS));
            assertTrue(future.isCancelled());
            assertFalse(input.closed);
            input.release.countDown();
            input.reader.get().join(2000);
            assertFalse(input.reader.get().isAlive());
            assertNotNull(created.get());
            assertClosed(created.get());
        } finally {
            input.close();
            input.joinReader();
        }
    }

    @Test
    void shouldCloseCompletedSessionWhenCallerAbandonsItAtHandoff() throws Exception {
        byte[] frame = frame();
        var future = new CompletableFuture<LinkSshLocalApiSession>();
        var created = new AtomicReference<LinkSshLocalApiSession>();
        try (var construction = captureFuture(future, created, true)) {
            assertThrows(SocketTimeoutException.class, () -> LinkSshLocalApiSessionInput.readWithin(
                    new ByteArrayInputStream(frame), LIFETIME, CLOCK, Duration.ofSeconds(2)));
            assertTrue(future.isDone());
            assertNotNull(created.get());
            assertClosed(created.get());
        } finally {
            if (created.get() != null) {
                created.get().close();
            }
            Arrays.fill(frame, (byte) 0);
        }
    }

    @Test
    void shouldPropagateCallerInterruptionAndRequestReaderCancellation() throws Exception {
        var input = new BlockingInput();
        var failure = new AtomicReference<Throwable>();
        Thread caller = Thread.ofVirtual().start(() -> {
            try (var unexpected = LinkSshLocalApiSessionInput.readWithin(
                    input, LIFETIME, CLOCK, Duration.ofSeconds(5))) {
                failure.set(new AssertionError("Interrupted startup must not return a session"));
            } catch (Throwable caught) {
                failure.set(caught);
            }
        });
        try {
            assertTrue(input.started.await(2, TimeUnit.SECONDS));
            caller.interrupt();
            caller.join(2000);
            assertFalse(caller.isAlive());
            assertInstanceOf(InterruptedException.class, failure.get());
            assertTrue(input.interrupted.await(2, TimeUnit.SECONDS));
            assertFalse(input.closed);
        } finally {
            caller.interrupt();
            input.close();
            input.joinReader();
            caller.join(2000);
        }
    }

    @Test
    void shouldPreserveIoRuntimeAndFatalCauses() {
        for (Throwable original : List.of(new IOException("synthetic pipe failure"),
                new IllegalStateException("synthetic state failure"), new AssertionError("synthetic fatal failure"))) {
            InputStream input = new InputStream() {
                @Override
                public int read() throws IOException {
                    if (original instanceof IOException io) throw io;
                    if (original instanceof RuntimeException runtime) throw runtime;
                    throw (Error) original;
                }
            };
            assertSame(original, assertThrows(Throwable.class, () ->
                    LinkSshLocalApiSessionInput.readWithin(input, LIFETIME, CLOCK, Duration.ofSeconds(2))));
        }
    }

    @Test
    void shouldRejectInvalidArgumentsAndPreexistingInterruptionBeforeReading() throws Exception {
        InputStream input = mock(InputStream.class);
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofNanos(-1), Duration.ofSeconds(10).plusNanos(1))) {
            assertThrows(IllegalArgumentException.class,
                    () -> LinkSshLocalApiSessionInput.readWithin(input, LIFETIME, CLOCK, invalid));
        }
        assertThrows(NullPointerException.class,
                () -> LinkSshLocalApiSessionInput.readWithin(null, LIFETIME, CLOCK, Duration.ofSeconds(1)));
        assertThrows(NullPointerException.class,
                () -> LinkSshLocalApiSessionInput.readWithin(input, null, CLOCK, Duration.ofSeconds(1)));
        assertThrows(NullPointerException.class,
                () -> LinkSshLocalApiSessionInput.readWithin(input, LIFETIME, null, Duration.ofSeconds(1)));
        assertThrows(NullPointerException.class,
                () -> LinkSshLocalApiSessionInput.readWithin(input, LIFETIME, CLOCK, null));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> LinkSshLocalApiSessionInput.readWithin(
                    input, LIFETIME, CLOCK, Duration.ofSeconds(1)));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(input);
    }

    /** Observe real result ownership while delegating future state changes to a real CompletableFuture. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static MockedConstruction<CompletableFuture> captureFuture(
            CompletableFuture<LinkSshLocalApiSession> actual,
            AtomicReference<LinkSshLocalApiSession> created,
            boolean abandonAtHandoff) {
        return mockConstruction(CompletableFuture.class,
                withSettings().defaultAnswer(delegatesTo(actual)), (mock, context) -> {
                    doAnswer(invocation -> {
                        LinkSshLocalApiSession session = invocation.getArgument(0);
                        created.set(session);
                        return actual.complete(session);
                    }).when(mock).complete(any());
                    if (abandonAtHandoff) {
                        doAnswer(invocation -> {
                            actual.get(2, TimeUnit.SECONDS);
                            throw new TimeoutException("Synthetic deadline and completion race");
                        }).when(mock).get(anyLong(), any(TimeUnit.class));
                    }
                });
    }

    private static void assertClosed(LinkSshLocalApiSession session) throws Exception {
        assertTrue(session.authenticate(new byte[32]).isEmpty());
        var field = LinkSshLocalApiSession.class.getDeclaredField("tokenDigest");
        field.setAccessible(true);
        assertArrayEquals(new byte[32], (byte[]) field.get(session));
    }

    private static byte[] frame() {
        byte[] frame = new byte[37];
        frame[0] = 0x4C;
        frame[1] = 0x53;
        frame[2] = 0x41;
        frame[3] = 0x53;
        frame[4] = 1;
        Arrays.fill(frame, 5, 37, (byte) 0x35);
        return frame;
    }

    private static final class BlockingInput extends ByteArrayInputStream {
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch interrupted = new CountDownLatch(1);
        private final AtomicReference<Thread> reader = new AtomicReference<>();
        private boolean closed;

        private BlockingInput() {
            super(frame());
        }

        @Override
        public int read() {
            blockOnce();
            return super.read();
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            blockOnce();
            return super.read(target, offset, length);
        }

        private void blockOnce() {
            if (!reader.compareAndSet(null, Thread.currentThread())) return;
            started.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (release.getCount() != 0) {
                if (System.nanoTime() >= deadline) throw new AssertionError("Test did not release input reader");
                try {
                    release.await(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    interrupted.countDown(); // Deliberately emulate a stream that does not abort its read.
                }
            }
        }

        @Override
        public void close() {
            closed = true;
            release.countDown();
        }

        private void joinReader() throws InterruptedException {
            if (reader.get() != null) reader.get().join(2000);
            Arrays.fill(buf, (byte) 0);
        }
    }
}
