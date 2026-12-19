package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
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
            .addFilters(new LinkSshLocalApiFilter(session, Set.of("http://localhost:1420")))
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
            verifyNoInteractions(inactive.getBean(SshHostKeyManagement.class));
        }
    }

    private MockHttpServletRequestBuilder validRequest() {
        return sourceRequest(path()).header("Authorization", "Bearer " + "35".repeat(32))
            .contentType(MediaType.APPLICATION_JSON).content(body());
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
        result.register(HttpTestConfiguration.class);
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
