package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshHostKeyController;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 验证真实本地认证过滤器到主机信任确认 Controller 的 HTTP 适配。
 *
 * <p>应用门面使用替身，不连接 SSH、数据库或系统密钥链；
 * 本测试验证身份绑定和协议，不重复证明应用层的过期及单次消费规则。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SshHostKeyHttpTest {

    private AnnotationConfigWebApplicationContext context;
    private SshHostKeyManagement hostKeys;
    private LinkSshLocalApiSession session;
    private MockMvc mvc;
    private final UUID hostId = UUID.randomUUID();
    private final UUID confirmationId = UUID.randomUUID();
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void startMvc() throws Exception {
        context = createContext(true);
        hostKeys = context.getBean(SshHostKeyManagement.class);
        // Publicly known synthetic bytes, never a runtime session credential.
        byte[] startup = HexFormat.of().parseHex("4c53415301" + "35".repeat(32));
        try {
            session = LinkSshLocalApiSessionInput.read(new ByteArrayInputStream(startup),
                Duration.ofMinutes(5), Clock.systemUTC());
        } finally {
            Arrays.fill(startup, (byte) 0);
        }
        mvc = MockMvcBuilders.webAppContextSetup(context)
            .addFilters(new LinkSshLocalApiFilter(session, Set.of("http://localhost:1420"),
                context.getBean(com.lavyoung.ai.linkssh.interfaces.HttpProblems.class)))
            .build();
    }

    @AfterEach
    void stopMvc() {
        session.close();
        context.close();
    }

    @Test
    void shouldBindConfirmationToBackendIdentityInsteadOfClientPrincipal() throws Exception {
        when(hostKeys.confirm(any())).thenReturn(SshHostKeyManagement.ConfirmationResult.CONFIRMED);
        mvc.perform(validRequest().principal(() -> "forged-client-identity"))
            .andExpect(status().isNoContent())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(content().string(""));
        var captured = ArgumentCaptor.forClass(SshHostKeyManagement.ConfirmCommand.class);
        verify(hostKeys).confirm(captured.capture());
        assertEquals(hostId, captured.getValue().hostId().value());
        assertEquals(confirmationId, captured.getValue().confirmationId());

        mvc.perform(validRequest()).andExpect(status().isNoContent());
        verify(hostKeys, times(2)).confirm(captured.capture());
        assertEquals(captured.getAllValues().get(0).callerSessionId(),
            captured.getAllValues().get(1).callerSessionId());
        verify(hostKeys, never()).probe(any());
    }

    @Test
    void shouldReturnChallengeAndBindProbeToTheSameBackendSessionAsConfirmation() throws Exception {
        var expiresAt = Instant.parse("2026-12-14T10:05:00Z");
        var challenge = new SshHostKeyManagement.Challenge(confirmationId, new HostId(hostId),
            new SshEndpoint("example.test", 2222, "operator"), "ssh-ed25519",
            new SshHostKeyFingerprint("SHA256:" + "A".repeat(43)), expiresAt);
        when(hostKeys.probe(any())).thenReturn(challenge);
        var response = mvc.perform(probeRequest().principal(() -> "forged-client")
                .param("sessionId", UUID.randomUUID().toString()))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn().getResponse();
        var body = json.readTree(response.getContentAsString());
        assertEquals(8, body.size());
        assertEquals(confirmationId.toString(), body.get("confirmationId").asString());
        assertEquals(hostId.toString(), body.get("hostId").asString());
        assertEquals("example.test", body.get("hostname").asString());
        assertEquals(2222, body.get("port").asInt());
        assertEquals("operator", body.get("username").asString());
        assertEquals("ssh-ed25519", body.get("keyAlgorithm").asString());
        assertEquals(challenge.fingerprint().value(), body.get("fingerprint").asString());
        assertEquals(expiresAt.toString(), body.get("expiresAt").asString());

        var probe = ArgumentCaptor.forClass(SshHostKeyManagement.ProbeCommand.class);
        verify(hostKeys).probe(probe.capture());
        assertEquals(hostId, probe.getValue().hostId().value());
        assertEquals(Duration.ofSeconds(10), probe.getValue().timeout());
        verify(hostKeys, never()).confirm(any());

        when(hostKeys.confirm(any())).thenReturn(SshHostKeyManagement.ConfirmationResult.CONFIRMED);
        mvc.perform(validRequest()).andExpect(status().isNoContent());
        var confirm = ArgumentCaptor.forClass(SshHostKeyManagement.ConfirmCommand.class);
        verify(hostKeys).confirm(confirm.capture());
        assertEquals(probe.getValue().callerSessionId(), confirm.getValue().callerSessionId());
    }

    @ParameterizedTest
    @CsvSource({
        "HOST_NOT_FOUND,404,HOST.NOT_FOUND",
        "ENDPOINT_CHANGED,409,EXECUTION.HOST_KEY_ENDPOINT_CHANGED",
        "HOST_ALREADY_TRUSTED,409,EXECUTION.HOST_ALREADY_TRUSTED",
        "CAPACITY_EXCEEDED,503,EXECUTION.HOST_KEY_PROBE_BUSY"
    })
    void shouldMapProbeRejectionsWithoutIssuingConfirmation(
        SshHostKeyManagement.ProbeRejection rejection, int statusCode, String code) throws Exception {
        when(hostKeys.probe(any())).thenReturn(rejection);
        mvc.perform(probeRequest())
            .andExpect(status().is(statusCode))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.code").value(code))
            .andExpect(jsonPath("$.confirmationId").doesNotExist());
        verify(hostKeys, never()).confirm(any());
    }

    @Test
    void shouldRejectUnauthenticatedProbeBeforeCallingUseCase() throws Exception {
        mvc.perform(sourceRequest(probePath())).andExpect(status().isUnauthorized());
        verifyNoInteractions(hostKeys);
    }

    @Test
    void shouldNotBindProbeCallerFromQueryParametersWithoutPrincipal() throws Exception {
        MockMvcBuilders.webAppContextSetup(context).build()
            .perform(post(probePath()).param("sessionId", UUID.randomUUID().toString()))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(hostKeys);
    }

    @ParameterizedTest
    @CsvSource({"TIMEOUT,504,EXECUTION.HOST_KEY_PROBE_TIMEOUT", "UNREACHABLE,502,EXECUTION.HOST_KEY_PROBE_UNREACHABLE", "UNEXPECTED,500,EXECUTION.HOST_KEY_PROBE_FAILED"})
    void shouldConvertProbeFailureOnlyAfterDiagnosticRecording(
        SshHostKeyManagement.ProbeFailure kind, int expectedStatus, String code) throws Exception {
        var failure = new SshHostKeyManagement.ProbeException(
            kind, new IllegalStateException("SYNTHETIC_SENSITIVE_MARKER"));
        when(hostKeys.probe(any())).thenThrow(failure);
        var response = mvc.perform(probeRequest()).andExpect(status().is(expectedStatus))
            .andExpect(jsonPath("$.code").value(code)).andExpect(header().string("Cache-Control", "no-store"))
            .andReturn().getResponse();
        var problem = json.readTree(response.getContentAsString());
        assertNotNull(UUID.fromString(problem.get("errorId").asString()));
        assertFalse(response.getContentAsString().contains("SYNTHETIC_SENSITIVE_MARKER"));
        assertFalse(problem.has("cause"));
        verify(hostKeys, never()).confirm(any());
    }

    @Test
    void shouldRestoreInterruptionAndPropagateItWithoutCreatingTrust() throws Exception {
        var interruption = new InterruptedException("synthetic cancellation");
        when(hostKeys.probe(any())).thenThrow(interruption);
        try {
            var propagated = assertThrows(ServletException.class, () -> mvc.perform(probeRequest()));
            assertSame(interruption, propagated.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
            verify(hostKeys, never()).confirm(any());
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @CsvSource({
        "zh-CN,主机不存在,本地服务认证已失效,请求体无效",
        "en-US,Host not found,Local API authentication required,Invalid request body"
    })
    void shouldLocalizeControllerAdviceAndFilterUsingTheSameFacade(
        String language, String hostTitle, String authenticationTitle, String requestTitle) throws Exception {
        when(hostKeys.confirm(any())).thenReturn(SshHostKeyManagement.ConfirmationResult.HOST_NOT_FOUND);
        mvc.perform(validRequest().header("Accept-Language", language))
            .andExpect(status().isNotFound())
            .andExpect(header().string("Content-Language", language))
            .andExpect(jsonPath("$.code").value("HOST.NOT_FOUND"))
            .andExpect(jsonPath("$.title").value(hostTitle));
        mvc.perform(sourceRequest(path()).header("Accept-Language", language))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("Content-Language", language))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.code").value("LOCAL_API.UNAUTHORIZED"))
            .andExpect(jsonPath("$.title").value(authenticationTitle));
        var invalid = mvc.perform(validRequest().header("Accept-Language", language)
                .content("{\"confirmationId\":\"SYNTHETIC_REJECTED_MARKER\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(header().string("Content-Language", language))
            .andExpect(jsonPath("$.code").value("REQUEST.BODY_INVALID"))
            .andExpect(jsonPath("$.title").value(requestTitle)).andReturn().getResponse();
        assertFalse(invalid.getContentAsString().contains("SYNTHETIC_REJECTED_MARKER"));
        verify(hostKeys, times(1)).confirm(any());
        verify(hostKeys, never()).probe(any());
    }

    @ParameterizedTest
    @CsvSource({
        "HOST_NOT_FOUND,404,HOST.NOT_FOUND",
        "INVALID_CONFIRMATION,409,EXECUTION.HOST_KEY_CONFIRMATION_INVALID",
        "ENDPOINT_CHANGED,409,EXECUTION.HOST_KEY_ENDPOINT_CHANGED",
        "HOST_KEY_CONFLICT,409,EXECUTION.HOST_KEY_CONFLICT"
    })
    void shouldMapBusinessRejectionsWithoutEchoingConfirmation(
        SshHostKeyManagement.ConfirmationResult result, int statusCode, String code) throws Exception {
        when(hostKeys.confirm(any())).thenReturn(result);
        var response = mvc.perform(validRequest())
            .andExpect(status().is(statusCode))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn().getResponse();
        String body = response.getContentAsString();
        var problem = json.readTree(body);
        assertEquals(statusCode, problem.get("status").asInt());
        assertEquals(code, problem.get("code").asString());
        assertFalse(body.contains(confirmationId.toString()));
        assertFalse(problem.has("cause"));
        assertFalse(problem.has("stackTrace"));
        verify(hostKeys).confirm(any());
    }

    @Test
    void shouldRejectMissingBearerBeforeCallingUseCase() throws Exception {
        mvc.perform(sourceRequest(path()).contentType(MediaType.APPLICATION_JSON).content(body()))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("WWW-Authenticate", "Bearer"))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.code").value("LOCAL_API.UNAUTHORIZED"));
        verifyNoInteractions(hostKeys);
    }

    @Test
    void shouldRejectClosedSessionBeforeCallingUseCase() throws Exception {
        session.close();
        mvc.perform(validRequest()).andExpect(status().isUnauthorized());
        verifyNoInteractions(hostKeys);
    }

    @Test
    void shouldRejectDisallowedOriginBeforeCallingUseCase() throws Exception {
        mvc.perform(validRequest().header("Origin", "https://untrusted.example"))
            .andExpect(status().isForbidden())
            .andExpect(header().string("Cache-Control", "no-store"));
        verifyNoInteractions(hostKeys);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"confirmationId\":null}", "{\"confirmationId\":\"not-a-uuid\"}", "{"})
    void shouldRejectInvalidBodyWithoutCallingUseCase(String body) throws Exception {
        mvc.perform(validRequest().content(body)).andExpect(status().isBadRequest());
        verifyNoInteractions(hostKeys);
    }

    @Test
    void shouldRejectInvalidPathWithoutCallingUseCase() throws Exception {
        mvc.perform(sourceRequest("/api/hosts/not-a-uuid/host-key/confirm")
                .header("Authorization", "Bearer " + "35".repeat(32))
                .contentType(MediaType.APPLICATION_JSON).content(body()))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(hostKeys);
    }

    @Test
    void shouldPropagateStorageFailureWithOriginalCauseInsteadOfReportingSuccess() {
        var cause = new IllegalStateException("synthetic internal failure");
        when(hostKeys.confirm(any())).thenThrow(cause);
        var failure = assertThrows(ServletException.class, () -> mvc.perform(validRequest()));
        assertSame(cause, failure.getCause());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-a-session-uuid", "00000000-0000-0000-0000-00000000000z"})
    void shouldRejectMalformedPrincipalEvenWhenControllerIsInvokedWithoutFilter(String name) throws Exception {
        MockMvc isolated = MockMvcBuilders.webAppContextSetup(context).build();
        isolated.perform(post(path()).principal(() -> name)
                .contentType(MediaType.APPLICATION_JSON).content(body()))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("WWW-Authenticate", "Bearer"))
            .andExpect(jsonPath("$.code").value("LOCAL_API.UNAUTHORIZED"));
        verifyNoInteractions(hostKeys);
    }

    @Test
    void shouldRejectAbsentPrincipalWhenInvokedWithoutFilter() throws Exception {
        MockMvcBuilders.webAppContextSetup(context).build()
            .perform(post(path()).contentType(MediaType.APPLICATION_JSON).content(body()))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(hostKeys);
    }

    @Test
    void shouldNotBindCallerSessionFromQueryParametersWithoutAuthenticatedPrincipal() throws Exception {
        when(hostKeys.confirm(any())).thenReturn(SshHostKeyManagement.ConfirmationResult.CONFIRMED);
        MockMvcBuilders.webAppContextSetup(context).build()
            .perform(post(path()).param("sessionId", UUID.randomUUID().toString())
                .param("caller.sessionId", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(body()))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(hostKeys);
    }

    @Test
    void shouldNotRegisterConfirmationRouteWithoutLocalWindowsProfile() throws Exception {
        try (var inactive = createContext(false)) {
            MockMvcBuilders.webAppContextSetup(inactive).build()
                .perform(post(path()).contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isNotFound());
            MockMvcBuilders.webAppContextSetup(inactive).build()
                .perform(post(probePath())).andExpect(status().isNotFound());
            verifyNoInteractions(inactive.getBean(SshHostKeyManagement.class));
        }
    }

    private MockHttpServletRequestBuilder validRequest() {
        return sourceRequest(path()).header("Authorization", "Bearer " + "35".repeat(32))
            .contentType(MediaType.APPLICATION_JSON).content(body());
    }

    private MockHttpServletRequestBuilder probeRequest() {
        return sourceRequest(probePath()).header("Authorization", "Bearer " + "35".repeat(32));
    }

    private String probePath() {
        return "/api/hosts/" + hostId + "/host-key/probe";
    }

    private MockHttpServletRequestBuilder sourceRequest(String path) {
        return post(path).header("Host", "127.0.0.1:8081").with(request -> {
            request.setRemoteAddr("127.0.0.1");
            request.setLocalAddr("127.0.0.1");
            request.setLocalPort(8081);
            return request;
        });
    }

    private String path() {
        return "/api/hosts/" + hostId + "/host-key/confirm";
    }

    private String body() {
        return "{\"confirmationId\":\"" + confirmationId + "\"}";
    }

    private static AnnotationConfigWebApplicationContext createContext(boolean active) {
        var result = new AnnotationConfigWebApplicationContext();
        result.setServletContext(new MockServletContext());
        if (active) {
            result.getEnvironment().setActiveProfiles("local-windows");
        }
        result.register(HttpTestConfiguration.class,
            com.lavyoung.ai.linkssh.interfaces.internal.rest.support.ProblemHttpConfiguration.class,
            com.lavyoung.ai.linkssh.interfaces.internal.rest.support.RequestProblemAdvice.class,
            com.lavyoung.ai.linkssh.interfaces.internal.rest.support.SshHostKeyProblemAdvice.class,
            com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshWebConfiguration.class);
        try {
            result.refresh();
            return result;
        } catch (RuntimeException | Error failure) {
            result.close();
            throw failure;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc
    @ComponentScan(basePackages = "com.lavyoung.ai.linkssh.interfaces", useDefaultFilters = false,
        includeFilters = {
            @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = SshHostKeyController.class),
            // Exact production configuration names keep the fixture isolated as the tutorial adds them.
            @ComponentScan.Filter(type = FilterType.REGEX,
                pattern = "com\\.lavyoung\\.ai\\.linkssh\\.interfaces\\.internal\\.rest\\.support\\.Local(CallerSessionWebConfiguration|ApiAuthenticationAdvice)")
        })
    static class HttpTestConfiguration {

        @Bean
        SshHostKeyManagement hostKeyManagement() {
            return mock(SshHostKeyManagement.class);
        }
    }
}
