package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.jayway.jsonpath.JsonPath;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.CallerSession;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput;
import com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.RequestUpgradeStrategy;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 使用真实流服务、问题响应、Spring 握手流程及认证过滤器验证候选绑定。
 *
 * <p>不连接 SSH 或升级真实网络连接。手工 101 只验证回调交接，
 * 不能替代后续 Handler、原生桥接和实际连接资源回收验收。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalHandshakeInterceptorTest {
    private static final WebSocketHandler HANDLER = new TextWebSocketHandler();
    private static final String KEY = SshTerminalHandshakeInterceptor.ATTACHMENT_ATTRIBUTE;
    private SshTerminalStreamTestSupport fixture;
    private WebSocketSession socket;
    private UUID caller;
    private SshTerminalStreamRegistry registry;
    private SshTerminalManagement terminals;
    private SshTerminalStreamService streams;
    private CallerSessionValidity sessions;
    private final HttpProblems problems = HttpProblemTestSupport.httpProblems();
    private SshTerminalCleanupDiagnostics diagnostics;
    private SshTerminalHandshakeInterceptor interceptor;
    private Opened opened;

    @BeforeEach
    void publishAnOwnedTerminalWithoutOpeningANetworkConnection() throws Exception {
        fixture = new SshTerminalStreamTestSupport();
        socket = fixture.socket;
        caller = fixture.caller;
        registry = fixture.registry;
        terminals = fixture.terminals;
        streams = fixture.service;
        sessions = fixture.sessions;
        diagnostics = fixture.diagnostics;
        interceptor = new SshTerminalHandshakeInterceptor(streams, problems, diagnostics);
        opened = fixture.open();
        clearInvocations(terminals, sessions, diagnostics);
    }

    @org.junit.jupiter.api.AfterEach
    void releaseOwnedTestResources() {
        fixture.close();
    }

    @Test
    void successfulUpgradeHandsOffTheOriginalCandidateAndKeepsTheTerminalSlot() throws Exception {
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();
        assertTrue(before(request, response, attributes));
        Attachment candidate = assertInstanceOf(Attachment.class, attributes.get(KEY));
        assertSame(candidate, request.getAttribute(KEY));
        assertEquals(caller, candidate.reservation().callerSessionId());
        assertEquals(opened.terminalId(), candidate.terminalId());
        response.setStatus(101);
        after(request, response, null);
        assertNull(request.getAttribute(KEY));
        assertTrue(streams.attach(candidate, socket));
        assertEquals(1, registry.size());
        assertFalse(streams.abortAttach(candidate));
        verifyNoInteractions(diagnostics);
    }

    @Test
    void failedUpgradeWithoutExceptionReleasesOnlyTheCandidate() throws Exception {
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();
        assertTrue(before(request, response, attributes));
        Attachment candidate = assertInstanceOf(Attachment.class, attributes.get(KEY));
        response.setStatus(400);
        after(request, response, null);
        assertNull(request.getAttribute(KEY));
        assertFalse(streams.attach(candidate, socket), "Failed upgrade must not leave a usable candidate");
        assertTrue(streams.beginAttach(caller, opened.terminalId()).isPresent());
        assertEquals(1, registry.size(), "Releasing a candidate must retain the real terminal's slot");
        verifyNoInteractions(diagnostics);
    }

    @ParameterizedTest
    @ValueSource(ints = {101, 500})
    void anUpgradeExceptionAbortsTheCandidateEvenIfTheResponseWas101(int status) throws Exception {
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();
        assertTrue(before(request, response, attributes));
        Attachment candidate = assertInstanceOf(Attachment.class, attributes.get(KEY));
        response.setStatus(status);
        after(request, response, new IllegalStateException("Synthetic upgrade failure"));
        assertFalse(streams.attach(candidate, socket));
        assertTrue(registry.find(caller, opened.terminalId()).flatMap(SshTerminalStream::beginAttach).isPresent());
        assertEquals(1, registry.size());
        verifyNoInteractions(diagnostics);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"unsupported", "linkssh.terminal.v1,other", "linkssh.terminal.v1,linkssh.terminal.v1"})
    void invalidSubprotocolCannotClaimATerminal(String protocol) throws Exception {
        MockHttpServletRequest request = request();
        request.removeHeader("Sec-WebSocket-Protocol");
        if (protocol != null) request.addHeader("Sec-WebSocket-Protocol", protocol);
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(before(request, response, new HashMap<>()));
        assertProblem(response, 400, "REQUEST.INVALID");
        assertTrue(registry.find(caller, opened.terminalId()).flatMap(SshTerminalStream::beginAttach).isPresent());
        verifyNoInteractions(sessions, diagnostics);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void invalidMethodQueryAndPathDoNotClaimACandidate(int invalid) throws Exception {
        MockHttpServletRequest request = request();
        switch (invalid) {
            case 0 -> request.setMethod("POST");
            case 1 -> request.setQueryString("unexpected=SYNTHETIC_QUERY_MARKER");
            case 2 -> request.setRequestURI("/deployment/api/ssh-terminals/SYNTHETIC_PATH_MARKER/stream");
            case 3 -> request.setRequestURI(request.getRequestURI() + ";unexpected=value");
            case 4 -> request.setRequestURI(request.getRequestURI() + "/extra");
            default -> throw new AssertionError("Unexpected fixture");
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(before(request, response, new HashMap<>()));
        assertProblem(response, 400, "REQUEST.INVALID");
        assertFalse(response.getContentAsString().contains("SYNTHETIC_"));
        assertTrue(registry.find(caller, opened.terminalId()).flatMap(SshTerminalStream::beginAttach).isPresent());
        verifyNoInteractions(sessions, diagnostics);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void absentAndMalformedPrincipalKeepTheAuthenticationChallenge(boolean absent) throws Exception {
        MockHttpServletRequest request = request();
        request.setUserPrincipal(absent ? null : () -> "not-an-identity");
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(before(request, response, new HashMap<>()));
        assertProblem(response, 401, "LOCAL_API.UNAUTHORIZED");
        assertEquals("Bearer", response.getHeader("WWW-Authenticate"));
        assertTrue(registry.find(caller, opened.terminalId()).flatMap(SshTerminalStream::beginAttach).isPresent());
        verifyNoInteractions(sessions, diagnostics);
    }

    @Test
    void expiredIdentityIsRejectedBeforeCandidateReservation() throws Exception {
        when(sessions.isActive(caller)).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(before(request(), response, new HashMap<>()));
        assertProblem(response, 401, "LOCAL_API.UNAUTHORIZED");
        assertEquals("Bearer", response.getHeader("WWW-Authenticate"));
        assertTrue(registry.find(caller, opened.terminalId()).flatMap(SshTerminalStream::beginAttach).isPresent());
        verifyNoInteractions(diagnostics);
    }

    @ParameterizedTest
    @CsvSource({"zh-CN,终端不可用", "en-US,Terminal unavailable"})
    void ownershipAndDuplicateBindingsUseTheSameLocalizedUnavailableResponse(String language, String title) throws Exception {
        MockHttpServletRequest foreign = request();
        foreign.setUserPrincipal(() -> UUID.randomUUID().toString());
        foreign.addHeader("Accept-Language", language);
        when(sessions.isActive(any(UUID.class))).thenReturn(true);
        MockHttpServletResponse rejected = new MockHttpServletResponse();
        assertFalse(before(foreign, rejected, new HashMap<>()));
        assertProblem(rejected, 404, "EXECUTION.TERMINAL_NOT_AVAILABLE");
        assertEquals(title, JsonPath.read(rejected.getContentAsString(), "$.title"));
        assertEquals(language, rejected.getHeader("Content-Language"));

        Map<String, Object> attributes = new HashMap<>();
        assertTrue(before(request(), new MockHttpServletResponse(), attributes));
        MockHttpServletRequest duplicate = request();
        duplicate.addHeader("Accept-Language", language);
        MockHttpServletResponse busy = new MockHttpServletResponse();
        assertFalse(before(duplicate, busy, new HashMap<>()));
        assertProblem(busy, 404, "EXECUTION.TERMINAL_NOT_AVAILABLE");
        assertEquals(title, JsonPath.read(busy.getContentAsString(), "$.title"));
        assertEquals(1, registry.size());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void attributePublicationFailureRollsBackAndPreservesTheOriginalFailure() throws Exception {
        MockHttpServletRequest request = spy(request());
        IllegalStateException raw = new IllegalStateException("Synthetic attribute publication failure");
        doThrow(raw).when(request).setAttribute(eq(KEY), any());
        IllegalStateException observed = assertThrows(IllegalStateException.class,
            () -> before(request, new MockHttpServletResponse(), new HashMap<>()));
        assertSame(raw, observed);
        assertTrue(registry.find(caller, opened.terminalId()).flatMap(SshTerminalStream::beginAttach).isPresent());
        assertEquals(1, registry.size());
        verifyNoInteractions(diagnostics);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void publicationAndRollbackFailuresKeepBothCausesAndPrioritizeFatalErrors(boolean fatal) {
        SshTerminalStreamService failing = spy(streams);
        Throwable cleanup = fatal ? new AssertionError("Synthetic fatal cleanup")
            : new IllegalStateException("Synthetic rollback failure");
        doThrow(cleanup).when(failing).abortAttach(any(Attachment.class));
        SshTerminalHandshakeInterceptor boundary = new SshTerminalHandshakeInterceptor(failing, problems, diagnostics);
        Throwable observed = assertThrows(Throwable.class, () -> boundary.beforeHandshake(
            new ServletServerHttpRequest(request()), new ServletServerHttpResponse(new MockHttpServletResponse()),
            HANDLER, Map.of()));
        if (fatal) {
            assertSame(cleanup, observed);
            assertInstanceOf(UnsupportedOperationException.class, observed.getSuppressed()[0]);
        } else {
            assertInstanceOf(UnsupportedOperationException.class, observed);
            assertSame(cleanup, observed.getSuppressed()[0]);
        }
        assertTrue(registry.find(caller, opened.terminalId()).flatMap(SshTerminalStream::beginAttach).isEmpty());
        assertEquals(1, registry.size());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void oldFailureCallbackCannotAbortANewerCandidate() throws Exception {
        MockHttpServletRequest oldRequest = request();
        Map<String, Object> oldAttributes = new HashMap<>();
        assertTrue(before(oldRequest, new MockHttpServletResponse(), oldAttributes));
        Attachment old = assertInstanceOf(Attachment.class, oldAttributes.get(KEY));
        assertTrue(streams.abortAttach(old));
        Map<String, Object> currentAttributes = new HashMap<>();
        assertTrue(before(request(), new MockHttpServletResponse(), currentAttributes));
        MockHttpServletResponse failed = new MockHttpServletResponse();
        failed.setStatus(400);
        after(oldRequest, failed, null);
        Attachment current = assertInstanceOf(Attachment.class, currentAttributes.get(KEY));
        assertTrue(streams.attach(current, socket));
        assertEquals(1, registry.size());
    }

    @Test
    void callbackRollbackFailureIsDiagnosedOnceAndKeepsTheTerminalSlot() throws Exception {
        SshTerminalStreamService failing = spy(streams);
        SshTerminalHandshakeInterceptor boundary = new SshTerminalHandshakeInterceptor(failing, problems, diagnostics);
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();
        assertTrue(boundary.beforeHandshake(new ServletServerHttpRequest(request),
            new ServletServerHttpResponse(response), HANDLER, attributes));
        Attachment candidate = assertInstanceOf(Attachment.class, attributes.get(KEY));
        IllegalStateException raw = new IllegalStateException("Synthetic callback rollback failure");
        doThrow(raw).when(failing).abortAttach(candidate);
        response.setStatus(400);
        boundary.afterHandshake(new ServletServerHttpRequest(request), new ServletServerHttpResponse(response), HANDLER, null);
        boundary.afterHandshake(new ServletServerHttpRequest(request), new ServletServerHttpResponse(response), HANDLER, null);
        verify(diagnostics).recordLifecycleFailure(raw);
        verifyNoMoreInteractions(diagnostics);
        assertNull(request.getAttribute(KEY));
        assertEquals(1, registry.size());
    }

    @Test
    void actualSpringUpgradeRejectionWithoutExceptionAbortsTheCandidate() throws Exception {
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();
        WebSocketHttpRequestHandler spring = new WebSocketHttpRequestHandler(HANDLER,
            new DefaultHandshakeHandler(mock(RequestUpgradeStrategy.class)));
        spring.setHandshakeInterceptors(List.of(interceptor));
        spring.handleRequest(request, response);
        assertEquals(400, response.getStatus(), "The standard handshake must reject an absent Upgrade header");
        assertNull(request.getAttribute(KEY));
        assertTrue(registry.find(caller, opened.terminalId()).flatMap(SshTerminalStream::beginAttach).isPresent());
        assertEquals(1, registry.size());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void componentUsesTheExistingAssemblyAndDoesNotRegisterRoutesOrStartScanning() {
        SshTerminalStreamConfigurationTest.runner(terminals)
            .withUserConfiguration(SshTerminalHandshakeInterceptor.class)
            .withBean(HttpProblems.class, () -> problems)
            .run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(SshTerminalHandshakeInterceptor.class);
                assertTrue(context.getBean(SshTerminalStreamLifecycle.class).isRunning());
                assertTrue(context.getBeansOfType(WebSocketHttpRequestHandler.class).isEmpty());
            });
        verifyNoInteractions(diagnostics);
    }

    @Test
    void componentIsAbsentOutsideTheDesktopLocalProfile() {
        new ApplicationContextRunner().withUserConfiguration(SshTerminalHandshakeInterceptor.class)
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SshTerminalHandshakeInterceptor.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 401, 403})
    void actualAuthenticationFilterKeepsOriginIdentityAndNoStoreBoundaries(int expected) throws Exception {
        // 公开合成启动帧，不能替换为用户实际启动材料。
        byte[] startup = HexFormat.of().parseHex("4c53415301" + "35".repeat(32));
        try (LinkSshLocalApiSession session = LinkSshLocalApiSessionInput.read(new ByteArrayInputStream(startup),
            Duration.ofMinutes(5), Clock.systemUTC())) {
            LinkSshLocalApiFilter filter = new LinkSshLocalApiFilter(session, Set.of("http://localhost:1420"), problems);
            MockHttpServletRequest request = request();
            request.setServerName("127.0.0.1");
            request.setServerPort(49161);
            request.setLocalPort(49161);
            request.setRemoteAddr("127.0.0.1");
            request.setLocalAddr("127.0.0.1");
            request.addHeader("Host", "127.0.0.1:49161");
            request.addHeader("Origin", expected == 403 ? "https://untrusted.invalid" : "http://localhost:1420");
            if (expected != 401) request.addHeader("Authorization", "Bearer " + "35".repeat(32));
            UUID forged = UUID.randomUUID();
            request.setUserPrincipal(() -> forged.toString());
            request.setParameter("callerSessionId", forged.toString());
            AtomicReference<HttpServletRequest> identified = new AtomicReference<>();
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, (accepted, ignored) -> identified.set((HttpServletRequest) accepted));
            assertEquals(expected, response.getStatus());
            assertEquals("no-store", response.getHeader("Cache-Control"));
            if (expected == 200) {
                HttpServletRequest trusted = identified.get();
                assertNotNull(trusted);
                UUID authenticated = CallerSession.fromLocalPrincipal(trusted.getUserPrincipal()).orElseThrow().sessionId();
                assertNotEquals(forged, authenticated);
                SshTerminalStreamRegistry filteredRegistry = new SshTerminalStreamRegistry(1);
                SshTerminalStreamService filteredStreams = new SshTerminalStreamService(terminals, session,
                    filteredRegistry, fixture.properties, fixture.io, fixture.cleanup,
                    new SshTerminalClientControlCodec(tools.jackson.databind.json.JsonMapper.builder().build()),
                    new SshTerminalServerControlCodec(tools.jackson.databind.json.JsonMapper.builder().build()), diagnostics);
                Reservation entry = new Reservation(UUID.randomUUID(), authenticated, SshSessionId.newId());
                SshTerminalStream flow = new SshTerminalStream(filteredStreams, entry);
                assertTrue(filteredRegistry.add(flow));
                flow.publish(new Opened(opened.terminalId(), entry.sessionId(), opened.size()), true);
                SshTerminalHandshakeInterceptor boundary = new SshTerminalHandshakeInterceptor(filteredStreams, problems, diagnostics);
                Map<String, Object> attributes = new HashMap<>();
                assertTrue(boundary.beforeHandshake(new ServletServerHttpRequest(trusted),
                    new ServletServerHttpResponse(response), HANDLER, attributes));
                Attachment candidate = assertInstanceOf(Attachment.class, attributes.get(KEY));
                assertEquals(authenticated, candidate.reservation().callerSessionId());
                response.setStatus(400);
                boundary.afterHandshake(new ServletServerHttpRequest(trusted),
                    new ServletServerHttpResponse(response), HANDLER, null);
                assertTrue(filteredStreams.beginAttach(authenticated, opened.terminalId()).isPresent());
                filteredRegistry.remove(flow);
                assertEquals("no-store", response.getHeader("Cache-Control"));
            } else {
                assertNull(identified.get(), "The handshake must not run after filter rejection");
            }
            verifyNoInteractions(diagnostics);
        } finally {
            Arrays.fill(startup, (byte) 0);
        }
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET",
            "/deployment/api/ssh-terminals/" + opened.terminalId().value() + "/stream");
        request.setContextPath("/deployment");
        request.setUserPrincipal(() -> caller.toString());
        request.addHeader("Sec-WebSocket-Protocol", SshTerminalHandshakeInterceptor.SUB_PROTOCOL);
        return request;
    }

    private boolean before(MockHttpServletRequest request, MockHttpServletResponse response,
                           Map<String, Object> attributes) throws Exception {
        boolean accepted = interceptor.beforeHandshake(new ServletServerHttpRequest(request),
            new ServletServerHttpResponse(response), HANDLER, attributes);
        if (accepted) fixture.attachment = (Attachment) attributes.get(KEY);
        return accepted;
    }

    private void after(MockHttpServletRequest request, MockHttpServletResponse response, Exception failure) {
        interceptor.afterHandshake(new ServletServerHttpRequest(request), new ServletServerHttpResponse(response), HANDLER, failure);
    }

    private static void assertProblem(MockHttpServletResponse response, int status, String code) throws Exception {
        assertEquals(status, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/problem+json"));
        Map<String, Object> body = JsonPath.read(response.getContentAsString(), "$");
        assertEquals(code, body.get("code"));
        assertFalse(body.containsKey("terminalId"));
        assertFalse(body.containsKey("cause"));
        assertFalse(body.containsKey("stackTrace"));
    }
}
