package com.lavyoung.ai.linkssh.session;

import org.junit.jupiter.api.Test;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 验证本地 API 会话的有效期、令牌所有权、关闭和并发，不接入真实认证入口。 */
class LinkSshLocalApiSessionTest {

    private static final Instant NOW = Instant.parse("2026-12-17T08:00:00Z");
    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void shouldReturnStableServerIdentityWithoutRetainingOrChangingInput() throws Exception {
        byte[] token = token();
        byte[] supplied = token.clone();
        try (var session = new LinkSshLocalApiSession(token, LIFETIME, CLOCK)) {
            assertArrayEquals(supplied, token);
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(token), storedDigest(session));
            UUID identity = session.authenticate(supplied).orElseThrow();
            Arrays.fill(token, (byte) 0);
            assertEquals(identity, session.authenticate(supplied).orElseThrow());
            assertFalse(Arrays.equals(token, supplied));
            assertFalse(session.toString().contains(identity.toString()));
        } finally {
            Arrays.fill(token, (byte) 0);
            Arrays.fill(supplied, (byte) 0);
        }
    }

    @Test
    void shouldRejectWrongTokensWithoutDisablingLegitimateSessionOrChangingArrays() {
        byte[] token = token();
        byte[] wrong = token.clone();
        wrong[0] ^= 1;
        byte[] expectedWrong = wrong.clone();
        try (var session = new LinkSshLocalApiSession(token, LIFETIME, CLOCK)) {
            UUID identity = session.authenticate(token).orElseThrow();
            assertTrue(session.authenticate(wrong).isEmpty());
            assertArrayEquals(expectedWrong, wrong);
            for (int length : List.of(0, 31, 33, 64)) {
                assertTrue(session.authenticate(new byte[length]).isEmpty());
            }
            assertEquals(identity, session.authenticate(token).orElseThrow());
        } finally {
            Arrays.fill(token, (byte) 0);
            Arrays.fill(wrong, (byte) 0);
            Arrays.fill(expectedWrong, (byte) 0);
        }
    }

    @Test
    void shouldExpireAtDeadlineWithoutSlidingAndRemainClosedIfClockMovesBack() throws Exception {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        byte[] token = token();
        try (var session = new LinkSshLocalApiSession(token, LIFETIME, clock)) {
            when(clock.instant()).thenReturn(NOW.plus(LIFETIME).minusNanos(1));
            assertTrue(session.authenticate(token).isPresent());
            when(clock.instant()).thenReturn(NOW.plus(LIFETIME));
            assertTrue(session.authenticate(token).isEmpty());
            assertArrayEquals(new byte[32], storedDigest(session));
            when(clock.instant()).thenReturn(NOW);
            assertTrue(session.authenticate(token).isEmpty());
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    @Test
    void shouldClearDigestOnIdempotentCloseAndRejectFurtherAuthentication() throws Exception {
        byte[] token = token();
        try (var session = new LinkSshLocalApiSession(token, LIFETIME, CLOCK)) {
            assertTrue(session.authenticate(token).isPresent());
            session.close();
            session.close();
            assertArrayEquals(new byte[32], storedDigest(session));
            assertTrue(session.authenticate(token).isEmpty());
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    @Test
    void shouldAssignIndependentIdentityToNewSessionEvenWithSameToken() {
        byte[] token = token();
        try (var first = new LinkSshLocalApiSession(token, LIFETIME, CLOCK);
             var second = new LinkSshLocalApiSession(token, LIFETIME, CLOCK)) {
            assertNotEquals(first.authenticate(token).orElseThrow(), second.authenticate(token).orElseThrow());
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    @Test
    void shouldRejectMissingArgumentsAndInvalidLifetimeOrTokenLength() {
        byte[] token = token();
        try {
            assertThrows(NullPointerException.class, () -> new LinkSshLocalApiSession(null, LIFETIME, CLOCK));
            assertThrows(NullPointerException.class, () -> new LinkSshLocalApiSession(token, null, CLOCK));
            assertThrows(NullPointerException.class, () -> new LinkSshLocalApiSession(token, LIFETIME, null));
            for (int length : List.of(0, 31, 33)) {
                assertThrows(IllegalArgumentException.class,
                        () -> new LinkSshLocalApiSession(new byte[length], LIFETIME, CLOCK));
            }
            for (Duration invalid : List.of(Duration.ZERO, Duration.ofNanos(-1), Duration.ofMinutes(30).plusNanos(1))) {
                assertThrows(IllegalArgumentException.class,
                        () -> new LinkSshLocalApiSession(token, invalid, CLOCK));
            }
            try (var session = new LinkSshLocalApiSession(token, Duration.ofMinutes(30), CLOCK)) {
                assertThrows(NullPointerException.class, () -> session.authenticate(null));
                assertTrue(session.authenticate(token).isPresent());
            }
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    @Test
    void shouldSerializeCloseWithConcurrentAuthenticationAndRejectAllCallsAfterClose() throws Exception {
        byte[] token = token();
        try (var session = new LinkSshLocalApiSession(token, LIFETIME, CLOCK);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            UUID identity = session.authenticate(token).orElseThrow();
            CountDownLatch ready = new CountDownLatch(9);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> attempts = new ArrayList<>();
            try {
                for (int index = 0; index < 8; index++) {
                    attempts.add(executor.submit(() -> {
                        ready.countDown();
                        assertTrue(start.await(3, TimeUnit.SECONDS));
                        session.authenticate(token).ifPresent(actual -> assertEquals(identity, actual));
                        return null;
                    }));
                }
                Future<?> close = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(3, TimeUnit.SECONDS));
                    session.close();
                    return null;
                });
                attempts.add(close);
                assertTrue(ready.await(3, TimeUnit.SECONDS));
                start.countDown();
                close.get(3, TimeUnit.SECONDS);
                for (int index = 0; index < 8; index++) {
                    assertTrue(session.authenticate(token).isEmpty());
                }
                for (var attempt : attempts) {
                    attempt.get(3, TimeUnit.SECONDS);
                }
                assertArrayEquals(new byte[32], storedDigest(session));
            } finally {
                start.countDown();
                attempts.forEach(attempt -> attempt.cancel(true));
            }
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    private static byte[] token() {
        byte[] token = new byte[32];
        new SecureRandom().nextBytes(token);
        return token;
    }

    private static byte[] storedDigest(LinkSshLocalApiSession session) throws ReflectiveOperationException {
        var field = LinkSshLocalApiSession.class.getDeclaredField("tokenDigest");
        field.setAccessible(true);
        return (byte[]) field.get(session);
    }
}
