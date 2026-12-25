package com.lavyoung.ai.linkssh.configuration;

import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

/** 验证会话初始化与资源销毁；只替换输入来源，不读取或关闭真实 System.in。 */
class LinkSshLocalApiSessionConfigurationTest {

    @Test
    void shouldNotCreateStartupResourcesWithoutDesktopLocalProfile() {
        try (var context = new AnnotationConfigApplicationContext(LinkSshLocalApiSessionConfiguration.class)) {
            assertTrue(context.getBeansOfType(LinkSshLocalApiSession.class).isEmpty());
            assertFalse(context.containsBean("linkSshLocalApiSessionInput"));
        }
    }

    @Test
    void shouldInitializeEagerSingletonAndDestroySessionBeforeInput() throws Exception {
        byte[] frame = frame();
        byte[] token = Arrays.copyOfRange(frame, 5, 37);
        var input = new TrackingInput(frame);
        LinkSshLocalApiSession session;
        try (var context = context(input)) {
            context.registerBean("unrelatedInput", InputStream.class, InputStream::nullInputStream);
            context.refresh();
            assertEquals(37, input.position());
            assertFalse(context.getBeanFactory().getBeanDefinition("linkSshLocalApiSession").isLazyInit());
            session = context.getBean(LinkSshLocalApiSession.class);
            input.session = session;
            assertSame(session, context.getBean("linkSshLocalApiSession"));
            assertEquals(1, context.getBeansOfType(LinkSshLocalApiSession.class).size());
            assertTrue(authenticate(session, token).isPresent());
            assertEquals(0, input.closeCount);
        } finally {
            Arrays.fill(frame, (byte) 0);
            Arrays.fill(token, (byte) 0);
        }
        assertEquals(1, input.closeCount);
        assertTrue(input.sessionClearedWhenClosed);
        assertArrayEquals(new byte[32], storedDigest(session));
    }

    @Test
    void shouldAbortInitializationAndCloseInputForMissingTruncatedOrMalformedFrame() {
        byte[] complete = frame();
        byte[] badMagic = frame();
        badMagic[0] ^= 1;
        byte[] badVersion = frame();
        badVersion[4] = 2;
        try {
            for (byte[] invalid : new byte[][] {new byte[0], Arrays.copyOf(complete, 13), badMagic, badVersion}) {
                var input = new TrackingInput(invalid);
                try (var context = context(input)) {
                    var failure = assertThrows(BeanCreationException.class, context::refresh);
                    assertInstanceOf(IOException.class, failure.getMostSpecificCause());
                    assertFalse(context.isActive());
                    assertEquals(1, input.closeCount);
                } finally {
                    Arrays.fill(invalid, (byte) 0);
                }
            }
        } finally {
            Arrays.fill(complete, (byte) 0);
            Arrays.fill(badMagic, (byte) 0);
            Arrays.fill(badVersion, (byte) 0);
        }
    }

    @Test
    void shouldUseTenSecondBudgetAndAbortOnTimeoutWithoutAnonymousFallback() throws Exception {
        var input = new TrackingInput(new byte[0]);
        var timeout = new SocketTimeoutException("synthetic startup timeout");
        try (var reader = mockStatic(LinkSshLocalApiSessionInput.class);
             var context = context(input)) {
            reader.when(() -> LinkSshLocalApiSessionInput.readWithin(eq(input), eq(Duration.ofMinutes(30)),
                    any(Clock.class), eq(Duration.ofSeconds(10)))).thenThrow(timeout);
            var failure = assertThrows(BeanCreationException.class, context::refresh);
            assertSame(timeout, failure.getMostSpecificCause());
            assertEquals(1, input.closeCount);
            assertFalse(context.isActive());
            reader.verify(() -> LinkSshLocalApiSessionInput.readWithin(eq(input), eq(Duration.ofMinutes(30)),
                    any(Clock.class), eq(Duration.ofSeconds(10))), times(1));
        }
    }

    @Test
    void shouldRestoreInterruptAndCloseInputWhenInitializationIsInterrupted() throws Exception {
        var input = new TrackingInput(new byte[0]);
        var interrupted = new InterruptedException("synthetic startup interruption");
        try (var reader = mockStatic(LinkSshLocalApiSessionInput.class);
             var context = context(input)) {
            reader.when(() -> LinkSshLocalApiSessionInput.readWithin(any(), any(), any(), any()))
                    .thenThrow(interrupted);
            var failure = assertThrows(BeanCreationException.class, context::refresh);
            assertSame(interrupted, failure.getMostSpecificCause());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, input.closeCount);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void shouldClearInitializedSessionWhenLaterBeanCreationFails() throws Exception {
        byte[] frame = frame();
        var input = new TrackingInput(frame);
        var captured = new AtomicReference<LinkSshLocalApiSession>();
        try (var context = context(input)) {
            context.registerBean("failingConsumer", Object.class, () -> {
                var session = context.getBean(LinkSshLocalApiSession.class);
                captured.set(session);
                input.session = session;
                throw new IllegalStateException("synthetic downstream initialization failure");
            });
            assertThrows(BeanCreationException.class, context::refresh);
            assertNotNull(captured.get());
            assertArrayEquals(new byte[32], storedDigest(captured.get()));
            assertEquals(1, input.closeCount);
            assertTrue(input.sessionClearedWhenClosed);
        } finally {
            Arrays.fill(frame, (byte) 0);
        }
    }

    private static AnnotationConfigApplicationContext context(TrackingInput input) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("desktop-local");
        context.registerBean(TrackingInput.class, () -> input,
                definition -> definition.setDestroyMethodName(""));
        context.register(TestInputConfiguration.class);
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    static class TestInputConfiguration extends LinkSshLocalApiSessionConfiguration {
        private final TrackingInput input;

        TestInputConfiguration(TrackingInput input) {
            this.input = input;
        }

        @Override
        @Bean(destroyMethod = "close")
        InputStream linkSshLocalApiSessionInput() {
            return input;
        }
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

    @SuppressWarnings("unchecked")
    private static Optional<UUID> authenticate(LinkSshLocalApiSession session, byte[] token) throws Exception {
        var method = LinkSshLocalApiSession.class.getDeclaredMethod("authenticate", byte[].class);
        method.setAccessible(true);
        return (Optional<UUID>) method.invoke(session, (Object) token);
    }

    private static byte[] storedDigest(LinkSshLocalApiSession session) throws ReflectiveOperationException {
        var field = LinkSshLocalApiSession.class.getDeclaredField("tokenDigest");
        field.setAccessible(true);
        return (byte[]) field.get(session);
    }

    private static final class TrackingInput extends ByteArrayInputStream {
        private int closeCount;
        private LinkSshLocalApiSession session;
        private boolean sessionClearedWhenClosed;

        private TrackingInput(byte[] input) {
            super(input);
        }

        private int position() {
            return pos;
        }

        @Override
        public void close() throws IOException {
            closeCount++;
            if (session != null) {
                try {
                    sessionClearedWhenClosed = Arrays.equals(new byte[32], storedDigest(session));
                } catch (ReflectiveOperationException failure) {
                    throw new IOException("Cannot inspect test session cleanup", failure);
                }
            }
            super.close();
        }
    }
}
