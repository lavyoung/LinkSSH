package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.LocalApiAuthenticationAdvice;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.LocalCallerSessionWebConfiguration;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.ProblemHttpConfiguration;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.RequestProblemAdvice;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.function.ThrowingConsumer;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 使用实际 Boot MVC/Jackson、本地认证及公开用例替身验证终端生命周期入口。
 *
 * <p>仅使用公开合成启动材料，不访问 SSH、数据库或系统密钥链。
 * 归属的具体业务规则由 Execution 测试覆盖，本测试验证可信身份向用例传递。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalHttpTest {
    private static final String PATH = "/api/ssh-terminals";
    private static final SshSessionId SESSION = new SshSessionId(UUID.randomUUID());
    private static final SshTerminalId TERMINAL = new SshTerminalId(UUID.randomUUID());
    private static final String BODY = "{\"sessionId\":\"" + SESSION.value() + "\",\"columns\":80,\"rows\":24}";

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
        .withPropertyValues("spring.profiles.active=desktop-local",
            "linkssh.ssh.timeouts.terminal-open=7s", "linkssh.ssh.timeouts.terminal-close=3s")
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
            HttpMessageConvertersAutoConfiguration.class, WebMvcAutoConfiguration.class))
        .withUserConfiguration(SshTerminalController.class, SshWebConfiguration.class,
            ProblemHttpConfiguration.class, RequestProblemAdvice.class,
            LocalCallerSessionWebConfiguration.class, LocalApiAuthenticationAdvice.class)
        .withBean(SshTerminalManagement.class, () -> mock(SshTerminalManagement.class));

    @Test
    void shouldOpenWithTrustedIdentityReturnFlatResultAndCloseWithoutReplaying() {
        withMvc(fixture -> {
            when(fixture.terminals.open(any())).thenReturn(new SshTerminalManagement.Opened(
                TERMINAL, SESSION, new SshTerminalSize(80, 24)));
            UUID forged = UUID.randomUUID();
            fixture.mvc.perform(authenticated(post(PATH)).principal(() -> forged.toString())
                    .param("callerSessionId", forged.toString()).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://127.0.0.1:8081" + PATH + "/" + TERMINAL.value()))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$.terminalId").value(TERMINAL.value().toString()))
                .andExpect(jsonPath("$.sessionId").value(SESSION.value().toString()))
                .andExpect(jsonPath("$.columns").value(80)).andExpect(jsonPath("$.rows").value(24));
            ArgumentCaptor<SshTerminalManagement.OpenCommand> commands =
                ArgumentCaptor.forClass(SshTerminalManagement.OpenCommand.class);
            verify(fixture.terminals).open(commands.capture());
            SshTerminalManagement.OpenCommand command = commands.getValue();
            assertNotEquals(forged, command.callerSessionId());
            assertEquals(SESSION, command.sessionId());
            assertEquals(new SshTerminalSize(80, 24), command.size());
            assertEquals(Duration.ofSeconds(7), command.timeout());
            for (int attempt = 0; attempt < 2; attempt++) {
                fixture.mvc.perform(authenticated(delete(PATH + "/" + TERMINAL.value())))
                    .andExpect(status().isNoContent()).andExpect(content().string(""))
                    .andExpect(header().string("Cache-Control", "no-store"));
            }
            verify(fixture.terminals, times(2)).close(command.callerSessionId(), TERMINAL, Duration.ofSeconds(3));
            verifyNoMoreInteractions(fixture.terminals);
        });
    }

    @Test
    void shouldKeepDeploymentPrefixAndDynamicPortInLocation() {
        withMvc(fixture -> {
            when(fixture.terminals.open(any())).thenReturn(new SshTerminalManagement.Opened(
                TERMINAL, SESSION, new SshTerminalSize(80, 24)));
            fixture.mvc.perform(authenticated(post("/deployment" + PATH).contextPath("/deployment"))
                    .with(request -> {
                        request.removeHeader("Host");
                        request.addHeader("Host", "127.0.0.1:49161");
                        request.setLocalPort(49161);
                        return request;
                    }).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location",
                    "http://127.0.0.1:49161/deployment" + PATH + "/" + TERMINAL.value()));
        });
    }

    @ParameterizedTest
    @CsvSource({"1,1", "1000,1000"})
    void shouldAcceptCharacterSizeBoundaries(int columns, int rows) {
        withMvc(fixture -> {
            when(fixture.terminals.open(any())).thenReturn(new SshTerminalManagement.Opened(
                TERMINAL, SESSION, new SshTerminalSize(columns, rows)));
            fixture.mvc.perform(authenticated(post(PATH)).contentType(MediaType.APPLICATION_JSON)
                    .content(BODY.replace("\"columns\":80", "\"columns\":" + columns)
                        .replace("\"rows\":24", "\"rows\":" + rows)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.columns").value(columns))
                .andExpect(jsonPath("$.rows").value(rows));
        });
    }

    @ParameterizedTest
    @CsvSource({
        "SESSION_NOT_AVAILABLE,404,SESSION_NOT_AVAILABLE,zh-CN,SSH 连接不可用",
        "SESSION_NOT_AVAILABLE,404,SESSION_NOT_AVAILABLE,en-US,SSH connection unavailable",
        "ALREADY_OPEN,409,TERMINAL_ALREADY_OPEN,zh-CN,终端已经打开",
        "ALREADY_OPEN,409,TERMINAL_ALREADY_OPEN,en-US,Terminal already open",
        "CAPACITY_EXCEEDED,503,TERMINAL_CAPACITY_EXCEEDED,zh-CN,终端容量已满",
        "CAPACITY_EXCEEDED,503,TERMINAL_CAPACITY_EXCEEDED,en-US,Terminal capacity reached"
    })
    void shouldMapAndLocalizeRejections(SshTerminalManagement.OpenRejection rejection, int expected,
                                        String code, String language, String title) {
        withMvc(fixture -> {
            when(fixture.terminals.open(any())).thenReturn(rejection);
            fixture.mvc.perform(authenticated(post(PATH)).header("Accept-Language", language)
                    .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().is(expected)).andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.code").value("EXECUTION." + code))
                .andExpect(jsonPath("$.title").value(title))
                .andExpect(jsonPath("$.terminalId").doesNotExist())
                .andExpect(jsonPath("$.cause").doesNotExist()).andExpect(jsonPath("$.stackTrace").doesNotExist());
            verify(fixture.terminals).open(any());
            verifyNoMoreInteractions(fixture.terminals);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{", "", "{\"sessionId\":null,\"columns\":80,\"rows\":24}",
        "{\"sessionId\":\"invalid\",\"columns\":80,\"rows\":24}",
        "{\"columns\":0,\"rows\":24}", "{\"columns\":1001,\"rows\":24}",
        "{\"columns\":80,\"rows\":0}", "{\"columns\":80,\"rows\":1001}"})
    void shouldRejectMissingMalformedAndOutOfRangeFields(String body) {
        withMvc(fixture -> {
            fixture.mvc.perform(authenticated(post(PATH)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(header().string("Cache-Control", "no-store"));
            verifyNoInteractions(fixture.terminals);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"columns\":0", "\"columns\":1001", "\"columns\":null", "\"rows\":0",
        "\"rows\":1001", "\"columns\":\"80\"", "\"columns\":80.1", "\"callerSessionId\":\"forged\"",
        "\"columns\":80,\"columns\":81"})
    void shouldEnforceActualValidationAndStrictJacksonPolicyWithValidParent(String fields) {
        withMvc(fixture -> {
            String body;
            if (fields.startsWith("\"callerSessionId\"")) {
                body = BODY.substring(0, BODY.length() - 1) + "," + fields + "}";
            } else {
                body = fields.startsWith("\"rows\"") ? BODY.replace("\"rows\":24", fields)
                    : BODY.replace("\"columns\":80", fields);
            }
            fixture.mvc.perform(authenticated(post(PATH)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
            verifyNoInteractions(fixture.terminals);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "DELETE"})
    void shouldRejectUnauthenticatedAndInvalidOriginRequestsBeforeUseCase(String method) {
        withMvc(fixture -> {
            fixture.mvc.perform(source(operation(method))).andExpect(status().isUnauthorized());
            fixture.mvc.perform(authenticated(operation(method)).header("Origin", "https://untrusted.invalid"))
                .andExpect(status().isForbidden());
            for (String identity : new String[]{null, "invalid-principal"}) {
                MockHttpServletRequestBuilder request = operation(method);
                if (identity != null) {
                    request.principal(() -> identity);
                }
                fixture.unfiltered.perform(request).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("LOCAL_API.UNAUTHORIZED"));
            }
            verifyNoInteractions(fixture.terminals);
        });
    }

    @Test
    void shouldRejectMalformedTerminalIdBeforeClose() {
        withMvc(fixture -> {
            fixture.mvc.perform(authenticated(delete(PATH + "/invalid"))).andExpect(status().isBadRequest());
            verifyNoInteractions(fixture.terminals);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "DELETE"})
    void shouldPreserveTechnicalFailuresAndSuppressedCauses(String method) {
        withMvc(fixture -> {
            IllegalStateException failure = new IllegalStateException("Synthetic internal diagnostic");
            failure.addSuppressed(new IllegalStateException("Synthetic cleanup failure"));
            if (method.equals("POST")) {
                when(fixture.terminals.open(any())).thenThrow(failure);
            } else {
                doThrow(failure).when(fixture.terminals).close(any(), any(), any());
            }
            ServletException propagated = assertThrows(ServletException.class,
                () -> fixture.mvc.perform(authenticated(operation(method))));
            assertSame(failure, propagated.getCause());
            assertEquals(1, propagated.getCause().getSuppressed().length);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "DELETE"})
    void shouldRestoreInterruptAndPreserveOriginalFailure(String method) {
        withMvc(fixture -> {
            InterruptedException failure = new InterruptedException("Synthetic interruption");
            if (method.equals("POST")) {
                when(fixture.terminals.open(any())).thenThrow(failure);
            } else {
                doThrow(failure).when(fixture.terminals).close(any(), any(), any());
            }
            try {
                ServletException propagated = assertThrows(ServletException.class,
                    () -> fixture.mvc.perform(authenticated(operation(method))));
                assertSame(failure, propagated.getCause());
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        });
    }

    @Test
    void shouldNotExposeRoutesOutsideDesktopLocalProfile() {
        runner.withPropertyValues("spring.profiles.active=remote-test").run(context -> {
            MockMvc mvc = MockMvcBuilders.webAppContextSetup(context.getSourceApplicationContext()).build();
            mvc.perform(operation("POST")).andExpect(status().isNotFound());
            mvc.perform(operation("DELETE")).andExpect(status().isNotFound());
            verifyNoInteractions(context.getBean(SshTerminalManagement.class));
        });
    }

    private void withMvc(ThrowingConsumer<Fixture> scenario) {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            // 公开合成测试帧，与用户实际启动令牌和凭据无关。
            byte[] startup = HexFormat.of().parseHex("4c53415301" + "35".repeat(32));
            try (LinkSshLocalApiSession session = LinkSshLocalApiSessionInput.read(new ByteArrayInputStream(startup),
                Duration.ofMinutes(5), Clock.systemUTC())) {
                MockMvc protectedMvc = MockMvcBuilders.webAppContextSetup(context.getSourceApplicationContext())
                    .addFilters(new LinkSshLocalApiFilter(session, Set.of("http://localhost:1420"),
                        context.getBean(HttpProblems.class))).build();
                scenario.acceptWithException(new Fixture(protectedMvc,
                    MockMvcBuilders.webAppContextSetup(context.getSourceApplicationContext()).build(),
                    context.getBean(SshTerminalManagement.class)));
            } finally {
                Arrays.fill(startup, (byte) 0);
            }
        });
    }

    private static MockHttpServletRequestBuilder operation(String method) {
        return method.equals("POST") ? post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
            : delete(PATH + "/" + TERMINAL.value());
    }

    private static MockHttpServletRequestBuilder authenticated(MockHttpServletRequestBuilder builder) {
        return source(builder).header("Authorization", "Bearer " + "35".repeat(32));
    }

    private static MockHttpServletRequestBuilder source(MockHttpServletRequestBuilder builder) {
        return builder.header("Host", "127.0.0.1:8081").with(request -> {
            request.setRemoteAddr("127.0.0.1");
            request.setLocalAddr("127.0.0.1");
            request.setLocalPort(8081);
            return request;
        });
    }

    /**
     * 当前测试拥有的 MVC 入口与公开应用门面替身。
     *
     * @param mvc        包含实际本地认证过滤器的 MVC
     * @param unfiltered 仅验证参数解析器身份拒绝的 MVC
     * @param terminals  当前容器中的终端用例替身
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    private record Fixture(MockMvc mvc, MockMvc unfiltered, SshTerminalManagement terminals) {
    }
}
