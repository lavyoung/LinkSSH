package com.lavyoung.ai.linkssh.session;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证本地请求来源、短期令牌和标准 Principal，不连接网络或输出令牌。 */
class LinkSshLocalApiFilterTest {

    private static final String ORIGIN = "http://localhost:1420";
    private static final Instant NOW = Instant.parse("2026-12-17T08:00:00Z");
    private final byte[] token = new byte[32];
    private final LinkSshLocalApiSession session;
    private final LinkSshLocalApiFilter filter;

    LinkSshLocalApiFilterTest() {
        Arrays.fill(token, (byte) 0x35);
        session = new LinkSshLocalApiSession(token, Duration.ofMinutes(5), Clock.fixed(NOW, ZoneOffset.UTC));
        filter = new LinkSshLocalApiFilter(session, Set.of(ORIGIN), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems());
    }

    @AfterEach
    void clearSession() {
        session.close();
        Arrays.fill(token, (byte) 0);
    }

    @Test
    void shouldProvideServerIdentityInsteadOfClientSuppliedIdentityOrRoles() throws Exception {
        var request = validRequest();
        request.setUserPrincipal(() -> "forged-client-identity");
        request.addUserRole("admin");
        var identified = new AtomicReference<HttpServletRequest>();
        var response = invoke(filter, request, identified);
        assertEquals(200, response.getStatus());
        assertNotNull(identified.get());
        UUID expected = session.authenticate(token).orElseThrow();
        assertEquals(expected.toString(), identified.get().getUserPrincipal().getName());
        assertEquals(expected.toString(), identified.get().getRemoteUser());
        assertEquals("Bearer", identified.get().getAuthType());
        assertFalse(identified.get().isUserInRole("admin"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals("forged-client-identity", request.getUserPrincipal().getName());
    }

    @Test
    void shouldRequireValidTokenForNativeRequestsWithoutOrigin() throws Exception {
        var request = validRequest();
        request.removeHeader("Origin");
        assertEquals(200, invoke(filter, request, new AtomicReference<>()).getStatus());
        request.removeHeader("Authorization");
        assertRejected(filter, request, 401);
    }

    @Test
    void shouldRejectRemoteOrNonLoopbackLocalAddressAndIgnoreForwardedHeaders() throws Exception {
        for (Consumer<MockHttpServletRequest> mutation : List.<Consumer<MockHttpServletRequest>>of(
                request -> request.setRemoteAddr("192.0.2.10"),
                request -> request.setLocalAddr("0.0.0.0"),
                request -> request.setRemoteAddr("::1"))) {
            var request = validRequest();
            mutation.accept(request);
            request.addHeader("X-Forwarded-For", "127.0.0.1");
            request.addHeader("X-Forwarded-Host", "127.0.0.1:8081");
            assertRejected(filter, request, 403);
        }
    }

    @Test
    void shouldRequireSingleHostWithActualPortAndAllowLocalhostCaseInsensitively() throws Exception {
        for (String host : List.of("attacker.invalid:8081", "127.0.0.1:8082", "127.0.0.1", "localhost:80")) {
            var request = validRequest();
            request.removeHeader("Host");
            request.addHeader("Host", host);
            assertRejected(filter, request, 403);
        }
        var missing = validRequest();
        missing.removeHeader("Host");
        assertRejected(filter, missing, 403);
        var repeated = validRequest();
        repeated.addHeader("Host", "localhost:8081");
        assertRejected(filter, repeated, 403);
        var localhost = validRequest();
        localhost.removeHeader("Host");
        localhost.addHeader("Host", "LOCALHOST:8081");
        assertEquals(200, invoke(filter, localhost, new AtomicReference<>()).getStatus());
    }

    @Test
    void shouldMatchCompleteOriginAndRejectDuplicateOrigins() throws Exception {
        for (String origin : List.of("null", "http://localhost:1420.attacker.invalid", "http://localhost:1421",
                "https://localhost:1420", "http://localhost:1420/", "http://localhost:1420 http://attacker.invalid")) {
            var request = validRequest();
            request.removeHeader("Origin");
            request.addHeader("Origin", origin);
            assertRejected(filter, request, 403);
        }
        var repeated = validRequest();
        repeated.addHeader("Origin", ORIGIN);
        assertRejected(filter, repeated, 403);
    }

    @Test
    void shouldRejectMissingDuplicateMalformedOrWrongTokenWithoutEchoingIt() throws Exception {
        String valid = authorization();
        for (String invalid : List.of("", "Basic " + "3".repeat(64), "Bearer " + "g".repeat(64),
                "Bearer " + "0".repeat(64), valid + " ", "Bearer " + "3".repeat(63), valid + "," + valid)) {
            var request = validRequest();
            request.removeHeader("Authorization");
            request.addHeader("Authorization", invalid);
            assertRejected(filter, request, 401);
        }
        var missing = validRequest();
        missing.removeHeader("Authorization");
        assertRejected(filter, missing, 401);
        var repeated = validRequest();
        repeated.addHeader("Authorization", valid);
        assertRejected(filter, repeated, 401);
        assertEquals(200, invoke(filter, validRequest(), new AtomicReference<>()).getStatus());
    }

    @Test
    void shouldRejectExpiredAndClosedSession() throws Exception {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        try (var expiring = new LinkSshLocalApiSession(token, Duration.ofSeconds(1), clock)) {
            var guarded = new LinkSshLocalApiFilter(expiring, Set.of(ORIGIN), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems());
            when(clock.instant()).thenReturn(NOW.plusSeconds(1));
            assertRejected(guarded, validRequest(), 401);
        }
        session.close();
        assertRejected(filter, validRequest(), 401);
    }

    @Test
    void shouldClearDecodedTokenBeforeDelegatingAndOnAuthenticationFailure() throws Exception {
        var recorded = new AtomicReference<byte[]>();
        var validator = mock(LinkSshLocalApiSession.class);
        when(validator.authenticate(any())).thenAnswer(invocation -> {
            recorded.set(invocation.getArgument(0));
            assertArrayEquals(token, recorded.get());
            return java.util.Optional.of(UUID.randomUUID());
        });
        var guarded = new LinkSshLocalApiFilter(validator, Set.of(ORIGIN), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems());
        guarded.doFilter(validRequest(), new MockHttpServletResponse(), (request, response) ->
                assertArrayEquals(new byte[32], recorded.get()));
        var failure = new IllegalStateException("synthetic internal diagnostic");
        doAnswer(invocation -> {
            recorded.set(invocation.getArgument(0));
            throw failure;
        }).when(validator).authenticate(any());
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> invoke(guarded, validRequest(), new AtomicReference<>())));
        assertArrayEquals(new byte[32], recorded.get());
    }

    @Test
    void shouldPropagateDownstreamFailureAfterClearingToken() throws Exception {
        var failure = new ServletException("synthetic downstream failure");
        var response = new MockHttpServletResponse();
        assertSame(failure, assertThrows(ServletException.class, () ->
                filter.doFilter(validRequest(), response, (request, result) -> { throw failure; })));
        assertFalse(response.getContentAsString().contains("synthetic"));
    }

    @Test
    void shouldCopyAllowedOriginsAndRejectInvalidConstructorArguments() throws Exception {
        var origins = new HashSet<>(Set.of(ORIGIN));
        var guarded = new LinkSshLocalApiFilter(session, origins, com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems());
        origins.clear();
        assertEquals(200, invoke(guarded, validRequest(), new AtomicReference<>()).getStatus());
        assertThrows(NullPointerException.class, () -> new LinkSshLocalApiFilter(null, Set.of(ORIGIN), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems()));
        assertThrows(NullPointerException.class, () -> new LinkSshLocalApiFilter(session, null, com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems()));
        assertThrows(IllegalArgumentException.class, () -> new LinkSshLocalApiFilter(session, Set.of(), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems()));
        assertThrows(IllegalArgumentException.class, () -> new LinkSshLocalApiFilter(session, Set.of(" "), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems()));
        assertThrows(IllegalArgumentException.class, () -> new LinkSshLocalApiFilter(session, Set.of("*"), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems()));
        assertThrows(IllegalArgumentException.class, () -> new LinkSshLocalApiFilter(session, Set.of("null"), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems()));
    }

    @Test
    void shouldAllowValidPreflightWithoutTokenOrInvokingApplication() throws Exception {
        session.close();
        var called = new AtomicReference<HttpServletRequest>();
        var response = invoke(filter, preflight(), called);
        assertEquals(200, response.getStatus());
        assertNull(called.get());
        assertEquals("", response.getContentAsString());
        assertEquals(ORIGIN, response.getHeader("Access-Control-Allow-Origin"));
        assertEquals("300", response.getHeader("Access-Control-Max-Age"));
        assertNull(response.getHeader("Access-Control-Allow-Credentials"));
        assertTrue(response.getHeader("Access-Control-Allow-Methods").contains("POST"));
        String headers = response.getHeader("Access-Control-Allow-Headers").toLowerCase(java.util.Locale.ROOT);
        assertTrue(headers.contains("authorization"));
        assertTrue(headers.contains("content-type"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }

    @Test
    void shouldCheckSourceBeforeEmittingCorsApproval() throws Exception {
        for (Consumer<MockHttpServletRequest> mutation : List.<Consumer<MockHttpServletRequest>>of(
                request -> request.setRemoteAddr("192.0.2.10"),
                request -> request.setLocalAddr("0.0.0.0"),
                request -> { request.removeHeader("Host"); request.addHeader("Host", "attacker.invalid:8081"); },
                request -> { request.removeHeader("Origin"); request.addHeader("Origin", "http://attacker.invalid"); })) {
            var request = preflight();
            mutation.accept(request);
            var called = new AtomicReference<HttpServletRequest>();
            var response = invoke(filter, request, called);
            assertEquals(403, response.getStatus());
            assertNull(called.get());
            assertNull(response.getHeader("Access-Control-Allow-Origin"));
            assertTrue(response.getContentAsString().contains("LOCAL_API.REQUEST_REJECTED"));
        }
    }

    @Test
    void shouldRejectPreflightForUnapprovedMethodOrHeader() throws Exception {
        for (Consumer<MockHttpServletRequest> mutation : List.<Consumer<MockHttpServletRequest>>of(
                request -> { request.removeHeader("Access-Control-Request-Method"); request.addHeader("Access-Control-Request-Method", "PATCH"); },
                request -> { request.removeHeader("Access-Control-Request-Headers"); request.addHeader("Access-Control-Request-Headers", "X-Forwarded-For"); })) {
            var request = preflight();
            mutation.accept(request);
            var called = new AtomicReference<HttpServletRequest>();
            var response = invoke(filter, request, called);
            assertEquals(403, response.getStatus());
            assertNull(called.get());
            assertNull(response.getHeader("Access-Control-Allow-Origin"));
            assertFalse(response.getContentAsString().contains(HexFormat.of().formatHex(token)));
        }
    }

    @Test
    void shouldAuthenticateOrdinaryOptionsInsteadOfSkippingAllOptions() throws Exception {
        var request = validRequest();
        request.setMethod("OPTIONS");
        request.removeHeader("Authorization");
        assertRejected(filter, request, 401);
        var authenticated = validRequest();
        authenticated.setMethod("OPTIONS");
        var called = new AtomicReference<HttpServletRequest>();
        assertEquals(200, invoke(filter, authenticated, called).getStatus());
        assertNotNull(called.get().getUserPrincipal());
    }

    @Test
    void shouldKeepCorsHeadersOnActualUnauthorizedResponses() throws Exception {
        var request = validRequest();
        request.removeHeader("Authorization");
        var called = new AtomicReference<HttpServletRequest>();
        var response = invoke(filter, request, called);
        assertEquals(401, response.getStatus());
        assertEquals(ORIGIN, response.getHeader("Access-Control-Allow-Origin"));
        assertEquals("Bearer", response.getHeader("WWW-Authenticate"));
        assertNull(called.get());
        assertNull(response.getHeader("Access-Control-Allow-Credentials"));
    }

    @Test
    void shouldExposeLocationForAuthenticatedActualRequests() throws Exception {
        var request = validRequest();
        request.setMethod("POST");
        var called = new AtomicReference<HttpServletRequest>();
        var response = invoke(filter, request, called);
        assertNotNull(called.get().getUserPrincipal());
        assertEquals(ORIGIN, response.getHeader("Access-Control-Allow-Origin"));
        assertEquals("Location, Content-Language", response.getHeader("Access-Control-Expose-Headers"));
        assertNull(response.getHeader("Access-Control-Allow-Credentials"));
    }

    private MockHttpServletRequest preflight() {
        var request = validRequest();
        request.setMethod("OPTIONS");
        request.removeHeader("Authorization");
        request.addHeader("Access-Control-Request-Method", "POST");
        request.addHeader("Access-Control-Request-Headers", "authorization,content-type");
        return request;
    }

    private MockHttpServletRequest validRequest() {
        var request = new MockHttpServletRequest("GET", "/api/hosts");
        request.setRemoteAddr("127.0.0.1");
        request.setLocalAddr("127.0.0.1");
        request.setLocalPort(8081);
        request.addHeader("Host", "127.0.0.1:8081");
        request.addHeader("Origin", ORIGIN);
        request.addHeader("Authorization", authorization());
        return request;
    }

    private String authorization() {
        return "Bearer " + HexFormat.of().formatHex(token);
    }

    private static MockHttpServletResponse invoke(LinkSshLocalApiFilter filter, MockHttpServletRequest request,
            AtomicReference<HttpServletRequest> called) throws ServletException, IOException {
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (incoming, outgoing) -> called.set((HttpServletRequest) incoming));
        return response;
    }

    private void assertRejected(LinkSshLocalApiFilter filter, MockHttpServletRequest request, int status) throws Exception {
        var called = new AtomicReference<HttpServletRequest>();
        var response = invoke(filter, request, called);
        assertNull(called.get());
        assertEquals(status, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/problem+json"));
        assertTrue(response.getContentAsString().contains(status == 401 ? "LOCAL_API.UNAUTHORIZED" : "LOCAL_API.REQUEST_REJECTED"));
        assertFalse(response.getContentAsString().contains(HexFormat.of().formatHex(token)));
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }
}
