package com.lavyoung.ai.linkssh.session;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证异步关闭、诊断及资源销毁，不读取 stdin 或访问个人存储。 */
class LinkSshLocalApiShutdownListenerTest {

    @Test
    void shouldCloseOwnerOnNonDaemonPlatformThreadWithoutClosingInput() throws Exception {
        var fixture = new OwnerFixture();
        var input = new TrackingInput(frame());
        var listener = new LinkSshLocalApiShutdownListener(fixture.owner, input);
        listener.onApplicationEvent(event(fixture.owner));

        assertTrue(fixture.closed.await(5, TimeUnit.SECONDS));
        assertFalse(fixture.closingThread.get().isVirtual());
        assertFalse(fixture.closingThread.get().isDaemon());
        assertFalse(input.closed);
        verify(fixture.owner, times(1)).close();
    }

    @Test
    void shouldLogParentDisconnectionAndCloseOwner() throws Exception {
        var fixture = new OwnerFixture();
        try (var logs = new LogCapture()) {
            new LinkSshLocalApiShutdownListener(fixture.owner, new TrackingInput(new byte[0]))
                    .onApplicationEvent(event(fixture.owner));

            assertTrue(fixture.closed.await(5, TimeUnit.SECONDS));
            assertTrue(logs.events.stream().anyMatch(entry -> entry.getFormattedMessage()
                    .contains("PARENT_DISCONNECTED")));
            assertTrue(logs.events.stream().allMatch(entry -> entry.getThrowableProxy() == null));
        }
    }

    @Test
    void shouldIgnoreForeignOrInactiveContextWithoutConsumingStartAttempt() throws Exception {
        var fixture = new OwnerFixture();
        var reads = new AtomicInteger();
        var input = new TrackingInput(frame()) {
            @Override
            public byte[] readNBytes(int length) {
                reads.incrementAndGet();
                return frame();
            }
        };
        var listener = new LinkSshLocalApiShutdownListener(fixture.owner, input);
        listener.onApplicationEvent(event(mock(ConfigurableApplicationContext.class)));
        fixture.active.set(false);
        listener.onApplicationEvent(event(fixture.owner));
        assertEquals(0, reads.get());
        verify(fixture.owner, never()).close();

        fixture.active.set(true);
        listener.onApplicationEvent(event(fixture.owner));
        assertTrue(fixture.closed.await(5, TimeUnit.SECONDS));
        assertEquals(1, reads.get());
    }

    @Test
    void shouldStartOnlyOneReaderForConcurrentAndRepeatedEvents() throws Exception {
        var fixture = new OwnerFixture();
        var input = new GatedInput();
        var listener = new LinkSshLocalApiShutdownListener(fixture.owner, input);
        try {
            try (var executor = Executors.newFixedThreadPool(4)) {
                var tasks = new ArrayList<java.util.concurrent.Future<?>>();
                for (int index = 0; index < 32; index++) {
                    tasks.add(executor.submit(() -> listener.onApplicationEvent(event(fixture.owner))));
                }
                for (var task : tasks) task.get(5, TimeUnit.SECONDS);
            }
            assertTrue(input.entered.await(5, TimeUnit.SECONDS));
            assertEquals(1, input.readers.get());
        } finally {
            input.release.countDown();
        }
        assertTrue(fixture.closed.await(5, TimeUnit.SECONDS));
        verify(fixture.owner, times(1)).close();
    }

    @Test
    void shouldPreserveIoFailureInDiagnosticAndStillCloseOwner() throws Exception {
        var fixture = new OwnerFixture();
        var failure = new IOException("synthetic controlled pipe failure");
        var input = new InputStream() {
            @Override
            public int read() throws IOException {
                throw failure;
            }
        };
        try (var logs = new LogCapture()) {
            new LinkSshLocalApiShutdownListener(fixture.owner, input)
                    .onApplicationEvent(event(fixture.owner));

            assertTrue(fixture.closed.await(5, TimeUnit.SECONDS));
            assertEquals(1, logs.failures().size());
            assertSame(failure, ((ThrowableProxy) logs.failures().getFirst().getThrowableProxy()).getThrowable());
        }
    }

    @Test
    void shouldFailClosedForTruncatedOrInvalidFrame() throws Exception {
        for (byte[] data : new byte[][] {{0x4C}, {0, 0, 0, 0, 1}, {0x4C, 0x53, 0x53, 0x44, 2}}) {
            var fixture = new OwnerFixture();
            try (var logs = new LogCapture()) {
                new LinkSshLocalApiShutdownListener(fixture.owner, new TrackingInput(data))
                        .onApplicationEvent(event(fixture.owner));

                assertTrue(fixture.closed.await(5, TimeUnit.SECONDS));
                assertEquals(1, logs.failures().size());
                assertInstanceOf(IOException.class,
                        ((ThrowableProxy) logs.failures().getFirst().getThrowableProxy()).getThrowable());
            }
        }
    }

    @Test
    void shouldNotRequestCloseAgainWhenOwnerClosesDuringRead() throws Exception {
        var fixture = new OwnerFixture();
        var finishedRead = new CountDownLatch(1);
        var input = new TrackingInput(frame()) {
            @Override
            public byte[] readNBytes(int length) {
                fixture.active.set(false);
                return frame();
            }
        };
        doAnswer(invocation -> {
            boolean active = fixture.active.get();
            if (!active) finishedRead.countDown();
            return active;
        }).when(fixture.owner).isActive();
        new LinkSshLocalApiShutdownListener(fixture.owner, input).onApplicationEvent(event(fixture.owner));

        assertTrue(finishedRead.await(5, TimeUnit.SECONDS));
        verify(fixture.owner, never()).close();
    }

    @Test
    void shouldRecordContextCloseFailureWithItsOriginalStack() throws Exception {
        var owner = mock(ConfigurableApplicationContext.class);
        when(owner.isActive()).thenReturn(true);
        var failure = new IllegalStateException("synthetic context close failure");
        doThrow(failure).when(owner).close();
        try (var logs = new LogCapture()) {
            new LinkSshLocalApiShutdownListener(owner, new TrackingInput(frame())).onApplicationEvent(event(owner));

            assertTrue(logs.failureRecorded.await(5, TimeUnit.SECONDS));
            assertEquals(1, logs.failures().size());
            assertSame(failure, ((ThrowableProxy) logs.failures().getFirst().getThrowableProxy()).getThrowable());
        }
    }

    @Test
    void shouldDestroySpringManagedResourceOnShutdownRequest() throws Exception {
        var destroyed = new CountDownLatch(1);
        var closeCompleted = new CountDownLatch(1);
        try (var owner = new GenericApplicationContext() {
            @Override
            public void close() {
                try {
                    super.close();
                } finally {
                    closeCompleted.countDown();
                }
            }
        }) {
            owner.registerBean("ownedResource", AutoCloseable.class,
                    () -> (AutoCloseable) destroyed::countDown, definition -> definition.setDestroyMethodName("close"));
            owner.refresh();
            new LinkSshLocalApiShutdownListener(owner, new TrackingInput(frame())).onApplicationEvent(event(owner));

            assertTrue(destroyed.await(5, TimeUnit.SECONDS));
            assertTrue(closeCompleted.await(5, TimeUnit.SECONDS));
            assertFalse(owner.isActive());
        }
    }

    @Test
    void shouldRejectMissingDependencies() {
        assertThrows(NullPointerException.class,
                () -> new LinkSshLocalApiShutdownListener(null, new TrackingInput(frame())));
        assertThrows(NullPointerException.class,
                () -> new LinkSshLocalApiShutdownListener(mock(ConfigurableApplicationContext.class), null));
    }

    @Test
    void shouldNotRegisterListenerOutsideDesktopLocalProfile() {
        try (var context = new AnnotationConfigApplicationContext(LinkSshLocalApiShutdownListener.class)) {
            assertTrue(context.getBeansOfType(LinkSshLocalApiShutdownListener.class).isEmpty());
        }
    }

    @Test
    void shouldBindNamedInputAndInitializeSessionBeforeListening() throws Exception {
        byte[] data = startupAndShutdownFrames();
        var input = new TrackingInput(data);
        var completed = new CountDownLatch(1);
        try (var context = new AnnotationConfigApplicationContext() {
            @Override
            public void close() {
                try {
                    super.close();
                } finally {
                    completed.countDown();
                }
            }
        }) {
            registerLocalBeans(context, input);
            context.registerBean("unrelatedInput", InputStream.class, () -> new InputStream() {
                @Override
                public int read() {
                    throw new AssertionError("Listener must use the qualified startup pipe");
                }
            });
            context.refresh();
            assertEquals(5, input.available(), "Startup must consume only the initialization frame");
            assertEquals(1, context.getBeansOfType(LinkSshLocalApiShutdownListener.class).size());
            assertFalse(input.closed);

            context.publishEvent(event(context));

            assertTrue(completed.await(5, TimeUnit.SECONDS));
            assertEquals(0, input.available());
            assertTrue(input.closed, "The container owns and closes its input bean");
            assertFalse(context.isActive());
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    @Test
    void shouldAbortListenerRegistrationWhenSessionInitializationFails() {
        byte[] data = startupAndShutdownFrames();
        data[0] = 0;
        var input = new TrackingInput(data);
        try (var context = new AnnotationConfigApplicationContext()) {
            registerLocalBeans(context, input);
            assertThrows(BeanCreationException.class, context::refresh);
            assertTrue(input.available() >= 5, "Shutdown frame must remain unread");
            assertTrue(input.closed);
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    @Test
    void shouldRequireInitializedSessionDependency() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("desktop-local");
            context.registerBean("linkSshLocalApiSessionInput", InputStream.class, InputStream::nullInputStream);
            context.register(LinkSshLocalApiShutdownListener.class);
            assertThrows(BeanCreationException.class, context::refresh);
        }
        assertThrows(NullPointerException.class, () -> new LinkSshLocalApiShutdownListener(
                mock(ConfigurableApplicationContext.class), new TrackingInput(frame()), null));
    }

    private static void registerLocalBeans(AnnotationConfigApplicationContext context, TrackingInput input) {
        context.getEnvironment().setActiveProfiles("desktop-local");
        context.registerBean("linkSshLocalApiSessionInput", InputStream.class, () -> input,
                definition -> definition.setDestroyMethodName("close"));
        context.registerBean(LinkSshLocalApiSession.class, () -> {
            try {
                return LinkSshLocalApiSessionInput.readWithin(input, Duration.ofMinutes(5),
                        Clock.systemUTC(), Duration.ofSeconds(2));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Synthetic session initialization interrupted", failure);
            } catch (IOException failure) {
                throw new IllegalStateException("Synthetic session initialization failed", failure);
            }
        });
        context.register(LinkSshLocalApiShutdownListener.class);
    }

    private static byte[] startupAndShutdownFrames() {
        byte[] data = new byte[42];
        System.arraycopy(new byte[] {'L', 'S', 'A', 'S', 1}, 0, data, 0, 5);
        Arrays.fill(data, 5, 37, (byte) 0x35);
        System.arraycopy(frame(), 0, data, 37, 5);
        return data;
    }

    private static byte[] frame() {
        return new byte[] {0x4C, 0x53, 0x53, 0x44, 1};
    }

    private static ApplicationReadyEvent event(ConfigurableApplicationContext owner) {
        var event = mock(ApplicationReadyEvent.class);
        when(event.getApplicationContext()).thenReturn(owner);
        return event;
    }

    private static final class OwnerFixture {
        private final ConfigurableApplicationContext owner = mock(ConfigurableApplicationContext.class);
        private final AtomicBoolean active = new AtomicBoolean(true);
        private final AtomicReference<Thread> closingThread = new AtomicReference<>();
        private final CountDownLatch closed = new CountDownLatch(1);

        private OwnerFixture() {
            when(owner.isActive()).thenAnswer(invocation -> active.get());
            doAnswer(invocation -> {
                closingThread.set(Thread.currentThread());
                active.set(false);
                closed.countDown();
                return null;
            }).when(owner).close();
        }
    }

    private static class TrackingInput extends ByteArrayInputStream {
        private boolean closed;

        private TrackingInput(byte[] data) {
            super(data);
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static final class GatedInput extends InputStream {
        private final AtomicInteger readers = new AtomicInteger();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public byte[] readNBytes(int length) throws IOException {
            readers.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Synthetic gate timeout");
                return frame();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IOException("Synthetic gate interrupted", failure);
            }
        }

        @Override
        public int read() {
            throw new AssertionError("Expected bounded frame read");
        }
    }

    private static final class LogCapture extends AppenderBase<ILoggingEvent> implements AutoCloseable {
        private final Logger logger = (Logger) LoggerFactory.getLogger(LinkSshLocalApiShutdownListener.class);
        private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();
        private final CountDownLatch failureRecorded = new CountDownLatch(1);

        private LogCapture() {
            setContext(logger.getLoggerContext());
            start();
            logger.addAppender(this);
        }

        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            events.add(event);
            if (event.getThrowableProxy() != null) failureRecorded.countDown();
        }

        private List<ILoggingEvent> failures() {
            return events.stream().filter(event -> event.getThrowableProxy() != null).toList();
        }

        @Override
        public void close() {
            logger.detachAppender(this);
            stop();
        }
    }
}
