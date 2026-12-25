package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.execution.*;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshSessionController;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 验证会话 HTTP 适配的 Profile、状态转换和幂等断开。
 *
 * <p>扫描真实 Controller，通过 MockMvc 执行 MVC 请求；公开应用门面使用替身，
 * 不导入其他模块 internal、不启动平台密钥链、数据库或 SSH 网络连接。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SshSessionHttpTest {

    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;
    private SshSessionManagement sessions;
    private HostManagement hosts;
    private final UUID caller = UUID.randomUUID();
    private final SshSessionId sessionId = new SshSessionId(UUID.randomUUID());
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void startMvc() {
        context = createContext(true);
        mvc = MockMvcBuilders.webAppContextSetup(context).defaultRequest(post("/").principal(() -> caller.toString()).header("Accept-Language", "en-US")).build();
        sessions = context.getBean(SshSessionManagement.class);
        hosts = context.getBean(HostManagement.class);
    }

    @AfterEach
    void stopMvc() {
        context.close();
    }

    @ParameterizedTest
    @EnumSource(SshSessionStatus.class)
    void shouldReturnPublicSessionStateAsFlatJson(SshSessionStatus state) throws Exception {
        when(sessions.findStatus(caller, sessionId)).thenReturn(Optional.of(state));
        var result = mvc.perform(get(path())).andExpect(status().isOk()).andReturn();
        var body = json.readTree(result.getResponse().getContentAsString());
        assertEquals(2, body.size());
        assertEquals(sessionId.value().toString(), body.get("sessionId").asString());
        assertEquals(state.name(), body.get("status").asString());
        verify(sessions).findStatus(caller, sessionId);
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldReturn404ForUnregisteredSession() throws Exception {
        when(sessions.findStatus(caller, sessionId)).thenReturn(Optional.empty());
        mvc.perform(get(path())).andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("EXECUTION.SESSION_NOT_FOUND"));
        verify(sessions).findStatus(caller, sessionId);
        verifyNoInteractions(hosts);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "DELETE"})
    void shouldRejectInvalidUuidBeforeCallingApplication(String method) throws Exception {
        var request = "GET".equals(method) ? get("/api/ssh-sessions/not-a-uuid")
            : delete("/api/ssh-sessions/not-a-uuid");
        mvc.perform(request).andExpect(status().isBadRequest());
        verifyNoInteractions(sessions, hosts);
    }

    @Test
    void shouldDelegateRepeatedDisconnectWithBoundedTimeoutAndReturn204() throws Exception {
        mvc.perform(delete(path())).andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(delete(path())).andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(sessions, times(2)).disconnect(caller, sessionId, Duration.ofSeconds(5));
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldNotConvertApplicationDisconnectFailureIntoSuccess() {
        var failure = new IllegalStateException("Simulated disconnect failure");
        doThrow(failure).when(sessions).disconnect(caller, sessionId, Duration.ofSeconds(5));
        var propagated = assertThrows(ServletException.class, () -> mvc.perform(delete(path())));
        assertSame(failure, propagated.getCause());
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldReturnConfigurationRequirementsWithoutRegisteringSession() throws Exception {
        for (boolean[] missing : new boolean[][] {{true, true}, {true, false}, {false, true}}) {
            org.mockito.Mockito.doAnswer(invocation -> {
                SshSessionManagement.ConnectCommand command = invocation.getArgument(0);
                return Optional.of(new SshConnectionResult.ConfigurationRequired(
                    command.sessionId(), missing[0], missing[1]));
            }).when(sessions).connect(any());
            var response = mvc.perform(post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"hostId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isConflict()).andReturn().getResponse();
            var body = json.readTree(response.getContentAsString());
            assertEquals("EXECUTION.CONFIGURATION_REQUIRED", body.get("code").asString());
            assertEquals(missing[0], body.get("credentialRequired").asBoolean());
            assertEquals(missing[1], body.get("hostKeyTrustRequired").asBoolean());
            org.junit.jupiter.api.Assertions.assertNull(body.get("sessionId"));
        }
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldCreateSessionWithGeneratedIdAndSupportStatusAndDisconnect() throws Exception {
        UUID hostId = UUID.randomUUID();
        when(sessions.connect(any())).thenAnswer(invocation -> {
            SshSessionManagement.ConnectCommand command = invocation.getArgument(0);
            return Optional.of(new SshConnectionResult.Connected(command.sessionId()));
        });
        var result = mvc.perform(post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON)
            .content("{\"hostId\":\"" + hostId + "\"}"))
            .andExpect(status().isCreated()).andReturn();
        var commands = ArgumentCaptor.forClass(SshSessionManagement.ConnectCommand.class);
        verify(sessions).connect(commands.capture());
        var command = commands.getValue();
        assertEquals(caller, command.callerSessionId());
        assertEquals(hostId, command.hostId().value());
        assertEquals(Duration.ofSeconds(10), command.connectTimeout());
        assertEquals(Duration.ofSeconds(10), command.authenticationTimeout());
        var body = json.readTree(result.getResponse().getContentAsString());
        assertEquals(2, body.size());
        assertEquals(command.sessionId().value().toString(), body.get("sessionId").asString());
        assertEquals("CONNECTED", body.get("status").asString());
        String location = result.getResponse().getHeader("Location");
        assertEquals("/api/ssh-sessions/" + command.sessionId().value(), location);

        when(sessions.findStatus(caller, command.sessionId())).thenReturn(Optional.of(SshSessionStatus.CONNECTED));
        mvc.perform(get(location)).andExpect(status().isOk());
        mvc.perform(delete(location)).andExpect(status().isNoContent());
        verify(sessions).disconnect(caller, command.sessionId(), Duration.ofSeconds(5));
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldGenerateNewSessionIdForEveryConnectionAttempt() throws Exception {
        when(sessions.connect(any())).thenAnswer(invocation -> {
            SshSessionManagement.ConnectCommand command = invocation.getArgument(0);
            return Optional.of(new SshConnectionResult.Connected(command.sessionId()));
        });
        String request = "{\"hostId\":\"" + UUID.randomUUID() + "\"}";
        mvc.perform(post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON).content(request))
            .andExpect(status().isCreated());
        mvc.perform(post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON).content(request))
            .andExpect(status().isCreated());
        var commands = ArgumentCaptor.forClass(SshSessionManagement.ConnectCommand.class);
        verify(sessions, times(2)).connect(commands.capture());
        assertNotEquals(commands.getAllValues().get(0).sessionId(), commands.getAllValues().get(1).sessionId());
    }

    @Test
    void shouldReturn404WhenConnectionHostDoesNotExist() throws Exception {
        when(sessions.connect(any())).thenReturn(Optional.empty());
        mvc.perform(post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON)
            .content("{\"hostId\":\"" + UUID.randomUUID() + "\"}"))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("HOST.NOT_FOUND"));
        verify(sessions).connect(any());
        verifyNoInteractions(hosts);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"hostId\":null}", "{\"hostId\":\"not-a-uuid\"}",
        "{\"hostId\":4}", "null", "{", ""})
    void shouldRejectInvalidConnectRequestBeforeCallingApplication(String request) throws Exception {
        mvc.perform(post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON).content(request))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(sessions, hosts);
    }

    @ParameterizedTest
    @CsvSource({"CREDENTIAL_UNAVAILABLE,409", "HOST_KEY_MISMATCH,409", "AUTHENTICATION_FAILED,422",
        "CONNECTION_TIMEOUT,504", "HOST_UNREACHABLE,502", "CLIENT_UNAVAILABLE,503", "UNEXPECTED_FAILURE,500"})
    void shouldMapConnectionFailureToSafeProblemResponse(SshConnectionFailure failure, int expectedStatus)
        throws Exception {
        when(sessions.connect(any())).thenAnswer(invocation -> {
            SshSessionManagement.ConnectCommand command = invocation.getArgument(0);
            return Optional.of(new SshConnectionResult.Failed(command.sessionId(), failure));
        });
        var response = mvc.perform(post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON)
            .content("{\"hostId\":\"" + UUID.randomUUID() + "\"}"))
            .andExpect(status().is(expectedStatus))
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON)).andReturn().getResponse();
        var command = ArgumentCaptor.forClass(SshSessionManagement.ConnectCommand.class);
        verify(sessions).connect(command.capture());
        var body = json.readTree(response.getContentAsString());
        assertEquals(expectedStatus, body.get("status").asInt());
        assertEquals("SSH connection failed", body.get("title").asString());
        assertEquals("SSH connection could not be established.", body.get("detail").asString());
        assertEquals(failure.name(), body.get("failure").asString());
        assertEquals(command.getValue().sessionId().value().toString(), body.get("sessionId").asString());
        assertFalse(body.has("cause"));
        assertFalse(body.has("stackTrace"));
        assertFalse(body.has("exception"));
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldPropagateUnexpectedConnectExceptionInsteadOfReturningSuccessOr400() {
        var failure = new IllegalStateException("Synthetic internal diagnostic");
        when(sessions.connect(any())).thenThrow(failure);
        var propagated = assertThrows(ServletException.class, () -> mvc.perform(
            post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"hostId\":\"" + UUID.randomUUID() + "\"}")
        ));
        assertSame(failure, propagated.getCause());
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldNotExposeSessionRoutesWithoutDesktopLocalProfile() throws Exception {
        try (var inactive = createContext(false)) {
            var inactiveMvc = MockMvcBuilders.webAppContextSetup(inactive).build();
            inactiveMvc.perform(get(path())).andExpect(status().isNotFound());
            inactiveMvc.perform(delete(path())).andExpect(status().isNotFound());
            inactiveMvc.perform(post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"hostId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNotFound());
            verifyNoInteractions(inactive.getBean(SshSessionManagement.class), inactive.getBean(HostManagement.class));
        }
    }

    private String path() {
        return "/api/ssh-sessions/" + sessionId.value();
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "GET", "DELETE"})
    void shouldRejectMissingOrMalformedIdentityBeforeApplication(String method) throws Exception {
        var withoutDefaultIdentity = MockMvcBuilders.webAppContextSetup(context).build();
        for (String identity : new String[]{null, "not-an-authenticated-uuid"}) {
            var request = switch (method) {
                case "POST" -> post("/api/ssh-sessions").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"hostId\":\"" + UUID.randomUUID() + "\"}");
                case "GET" -> get(path());
                default -> delete(path());
            };
            if (identity != null) {
                request.principal(() -> identity);
            }
            withoutDefaultIdentity.perform(request).andExpect(status().isUnauthorized())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                    .string("WWW-Authenticate", "Bearer"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                    .value("LOCAL_API.UNAUTHORIZED"));
        }
        verifyNoInteractions(sessions, hosts);
    }

    @ParameterizedTest
    @CsvSource({"en-US,SSH session cannot be created", "zh-CN,暂时无法创建 SSH 会话"})
    void shouldReturnLocalizedBusyRejectionWithoutClaimingARegisteredSession(String language, String title)
        throws Exception {
        when(sessions.connect(any())).thenAnswer(invocation -> {
            SshSessionManagement.ConnectCommand command = invocation.getArgument(0);
            return Optional.of(new SshConnectionResult.Busy(command.sessionId()));
        });
        mvc.perform(post("/api/ssh-sessions").header("Accept-Language", language)
                .contentType(MediaType.APPLICATION_JSON).content("{\"hostId\":\"" + UUID.randomUUID() + "\"}"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                .value("EXECUTION.SESSION_BUSY"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.title").value(title))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.sessionId").doesNotExist())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().doesNotExist("Location"));
    }

    @Test
    void shouldUseFilterIdentityForConnectQueryAndDisconnectInsteadOfForgedPrincipal() throws Exception {
        // Publicly known synthetic startup bytes; never a real application credential.
        byte[] startup = java.util.HexFormat.of().parseHex("4c53415301" + "35".repeat(32));
        try (var local = com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput.read(
            new java.io.ByteArrayInputStream(startup), Duration.ofMinutes(5), java.time.Clock.systemUTC())) {
            var filtered = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(new com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter(local,
                    java.util.Set.of("http://localhost:1420"),
                    context.getBean(com.lavyoung.ai.linkssh.interfaces.HttpProblems.class))).build();
            when(sessions.connect(any())).thenAnswer(invocation -> {
                SshSessionManagement.ConnectCommand command = invocation.getArgument(0);
                return Optional.of(new SshConnectionResult.Connected(command.sessionId()));
            });
            UUID forged = UUID.randomUUID();
            var response = filtered.perform(authenticated(post("/api/ssh-sessions"))
                    .principal(() -> forged.toString()).param("callerSessionId", forged.toString())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"hostId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                    .string("Cache-Control", "no-store")).andReturn().getResponse();
            var commands = ArgumentCaptor.forClass(SshSessionManagement.ConnectCommand.class);
            verify(sessions).connect(commands.capture());
            var command = commands.getValue();
            assertNotEquals(forged, command.callerSessionId());
            when(sessions.findStatus(command.callerSessionId(), command.sessionId()))
                .thenReturn(Optional.of(SshSessionStatus.CONNECTED));
            String location = response.getHeader("Location");
            filtered.perform(authenticated(get(location)).principal(() -> forged.toString()))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                    .string("Cache-Control", "no-store"));
            filtered.perform(authenticated(delete(location)).principal(() -> forged.toString()))
                .andExpect(status().isNoContent())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                    .string("Cache-Control", "no-store"));
            verify(sessions).findStatus(command.callerSessionId(), command.sessionId());
            verify(sessions).disconnect(command.callerSessionId(), command.sessionId(), Duration.ofSeconds(5));
        } finally {
            java.util.Arrays.fill(startup, (byte) 0);
        }
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder authenticated(
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder) {
        return builder.header("Host", "127.0.0.1:8081")
            .header("Authorization", "Bearer " + "35".repeat(32)).with(request -> {
                request.setRemoteAddr("127.0.0.1");
                request.setLocalAddr("127.0.0.1");
                request.setLocalPort(8081);
                return request;
            });
    }

    private AnnotationConfigWebApplicationContext createContext(boolean active) {
        var result = new AnnotationConfigWebApplicationContext();
        try {
            result.setServletContext(new MockServletContext());
            if (active) {
                result.getEnvironment().setActiveProfiles("desktop-local");
            }
            result.register(HttpTestConfiguration.class,
                com.lavyoung.ai.linkssh.interfaces.internal.rest.support.ProblemHttpConfiguration.class,
                com.lavyoung.ai.linkssh.interfaces.internal.rest.support.RequestProblemAdvice.class,
                com.lavyoung.ai.linkssh.interfaces.internal.rest.support.LocalCallerSessionWebConfiguration.class,
                com.lavyoung.ai.linkssh.interfaces.internal.rest.support.LocalApiAuthenticationAdvice.class,
                com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshWebConfiguration.class);
            result.refresh();
            return result;
        } catch (RuntimeException | Error failure) {
            try {
                result.close();
            } catch (RuntimeException | Error closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc
    @ComponentScan(basePackages = "com.lavyoung.ai.linkssh.interfaces", useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = SshSessionController.class))
    static class HttpTestConfiguration {

        @Bean
        SshSessionManagement sessionManagement() {
            return mock(SshSessionManagement.class);
        }

        @Bean
        HostManagement hostManagement() {
            return mock(HostManagement.class);
        }
    }
}
