package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshCredentialManagement;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.LocalApiAuthenticationAdvice;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.LocalCallerSessionWebConfiguration;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.ProblemHttpConfiguration;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.RequestProblemAdvice;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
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
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 使用实际 Boot MVC/Jackson 配置和本地过滤器验证密码入口；仅替换公开应用门面。
 * 测试材料全部为公开合成数据，不连接 SSH、数据库或系统密钥链。
 */
class SshCredentialHttpTest {
    private static final UUID HOST_ID = UUID.randomUUID();
    private static final String PATH = "/api/hosts/" + HOST_ID + "/credential/password";
    private static final String BODY = """
        {"hostname":"example.test","port":22,"username":"operator","password":" \\u8bd5 "}
        """.strip();

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
        .withPropertyValues("spring.profiles.active=desktop-local")
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
            HttpMessageConvertersAutoConfiguration.class, WebMvcAutoConfiguration.class))
        .withUserConfiguration(SshCredentialController.class, ConfigurePasswordRequestBodyAdvice.class,
            ProblemHttpConfiguration.class, RequestProblemAdvice.class,
            LocalCallerSessionWebConfiguration.class, LocalApiAuthenticationAdvice.class)
        .withBean(SshCredentialManagement.class, () -> mock(SshCredentialManagement.class));

    @ParameterizedTest
    @CsvSource({
        "ASSOCIATED,204,unused",
        "HOST_NOT_FOUND,404,HOST.NOT_FOUND",
        "ENDPOINT_CHANGED,409,EXECUTION.CREDENTIAL_ENDPOINT_CHANGED",
        "CREDENTIAL_ALREADY_CONFIGURED,409,EXECUTION.CREDENTIAL_ALREADY_CONFIGURED"
    })
    void shouldMapBusinessResultsAndClearTheBorrowedPassword(
        HostManagement.CredentialAssociationResult result, int statusCode, String code) {
        withMvc(fixture -> {
            when(fixture.credentials.configurePassword(any(), any(), any())).thenAnswer(invocation -> {
                assertEquals(new HostId(HOST_ID), invocation.getArgument(0));
                assertEquals(new SshEndpoint("example.test", 22, "operator"), invocation.getArgument(1));
                assertArrayEquals(new char[]{' ', '\u8bd5', ' '}, invocation.getArgument(2));
                return result;
            });
            var response = fixture.mvc.perform(validRequest().principal(() -> "forged-client-principal"))
                .andExpect(status().is(statusCode)).andExpect(header().string("Cache-Control", "no-store"));
            if (statusCode == 204) {
                response.andExpect(content().string("")).andExpect(header().doesNotExist("Location"));
            } else {
                response.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value(code));
            }
            String body = response.andReturn().getResponse().getContentAsString();
            assertFalse(body.contains("\"credentialReference\""));
            assertFalse(body.contains("\"password\""));
            assertBorrowedPasswordCleared(fixture.credentials);
        });
    }

    @ParameterizedTest
    @CsvSource({
        "ENDPOINT_CHANGED,zh-CN,主机配置已变化",
        "ENDPOINT_CHANGED,en-US,Host configuration changed",
        "CREDENTIAL_ALREADY_CONFIGURED,zh-CN,主机已配置凭据",
        "CREDENTIAL_ALREADY_CONFIGURED,en-US,Host credentials already configured"
    })
    void shouldLocalizeCredentialRejections(HostManagement.CredentialAssociationResult result,
                                            String language, String title) {
        withMvc(fixture -> {
            when(fixture.credentials.configurePassword(any(), any(), any())).thenReturn(result);
            fixture.mvc.perform(validRequest().header("Accept-Language", language))
                .andExpect(status().isConflict()).andExpect(header().string("Content-Language", language))
                .andExpect(jsonPath("$.title").value(title));
            assertBorrowedPasswordCleared(fixture.credentials);
        });
    }

    @Test
    void shouldRejectUnauthenticatedInputBeforeParsingTheBody() {
        withMvc(fixture -> {
            fixture.mvc.perform(sourceRequest(PATH).content("{"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("LOCAL_API.UNAUTHORIZED"));
            verifyNoInteractions(fixture.credentials);
        });
    }

    @Test
    void shouldRejectAnUntrustedOriginBeforeParsingTheBody() {
        withMvc(fixture -> {
            fixture.mvc.perform(validRequest().header("Origin", "https://untrusted.example").content("{"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("LOCAL_API.REQUEST_REJECTED"));
            verifyNoInteractions(fixture.credentials);
        });
    }

    @Test
    void shouldRequireCallerResolutionEvenWithoutTheFilter() {
        withMvc(fixture -> {
            fixture.unfiltered.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"));
            verifyNoInteractions(fixture.credentials);
        });
    }

    @Test
    void shouldRejectAnInvalidHostIdBeforeParsingTheBody() {
        withMvc(fixture -> {
            fixture.mvc.perform(sourceRequest("/api/hosts/not-a-uuid/credential/password")
                    .header("Authorization", "Bearer " + "35".repeat(32)).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQUEST.INVALID"));
            verifyNoInteractions(fixture.credentials);
        });
    }

    @ParameterizedTest(name = "reject {0}")
    @MethodSource("invalidBodies")
    void shouldRejectInvalidJsonWithoutInvokingTheApplication(String description, String input) {
        withMvc(fixture -> {
            var response = fixture.mvc.perform(validRequest().content(input))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQUEST.BODY_INVALID"))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse();
            assertFalse(response.getContentAsString().contains("SYNTHETIC_MARKER"));
            verifyNoInteractions(fixture.credentials);
        });
    }

    @Test
    void shouldRejectAnOversizedPasswordRequestBeforeTheApplication() {
        withMvc(fixture -> {
            int size = BODY.getBytes(StandardCharsets.UTF_8).length;
            fixture.mvc.perform(validRequest().content(BODY + " ".repeat(64 * 1024 + 1 - size)))
                .andExpect(status().is(413)).andExpect(jsonPath("$.code").value("REQUEST.BODY_TOO_LARGE"))
                .andExpect(header().string("Cache-Control", "no-store"));
            verifyNoInteractions(fixture.credentials);
        });
    }

    @Test
    void shouldPreserveAnApplicationFailureAndClearItsPasswordArray() {
        withMvc(fixture -> {
            var failure = new IllegalStateException("synthetic application failure");
            when(fixture.credentials.configurePassword(any(), any(), any())).thenThrow(failure);
            var actual = assertThrows(ServletException.class, () -> fixture.mvc.perform(validRequest()));
            assertSame(failure, actual.getCause());
            assertBorrowedPasswordCleared(fixture.credentials);
        });
    }

    @Test
    void shouldNotExposeTheRouteOutsideTheDesktopLocalProfile() {
        runner.withPropertyValues("spring.profiles.active=remote-test").run(context -> {
            assertThat(context).hasNotFailed();
            MockMvcBuilders.webAppContextSetup(context.getSourceApplicationContext()).build()
                .perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isNotFound());
            verifyNoInteractions(context.getBean(SshCredentialManagement.class));
        });
    }

    private void withMvc(ThrowingConsumer<Fixture> scenario) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            // Publicly known synthetic startup frame; no real session token is read.
            byte[] startup = HexFormat.of().parseHex("4c53415301" + "35".repeat(32));
            try (var session = LinkSshLocalApiSessionInput.read(new ByteArrayInputStream(startup),
                Duration.ofMinutes(5), Clock.systemUTC())) {
                Arrays.fill(startup, (byte) 0);
                var web = context.getSourceApplicationContext();
                MockMvc protectedMvc = MockMvcBuilders.webAppContextSetup(web)
                    .addFilters(new LinkSshLocalApiFilter(session, Set.of("http://localhost:1420"),
                        context.getBean(HttpProblems.class))).build();
                scenario.acceptWithException(new Fixture(protectedMvc,
                    MockMvcBuilders.webAppContextSetup(web).build(), context.getBean(SshCredentialManagement.class)));
            } finally {
                Arrays.fill(startup, (byte) 0);
            }
        });
    }

    private static MockHttpServletRequestBuilder validRequest() {
        return sourceRequest(PATH).header("Authorization", "Bearer " + "35".repeat(32));
    }

    private static MockHttpServletRequestBuilder sourceRequest(String path) {
        return post(path).header("Host", "127.0.0.1:8081").contentType(MediaType.APPLICATION_JSON).content(BODY)
            .with(request -> {
                request.setRemoteAddr("127.0.0.1");
                request.setLocalAddr("127.0.0.1");
                request.setLocalPort(8081);
                return request;
            });
    }

    private static void assertBorrowedPasswordCleared(SshCredentialManagement credentials) {
        var password = ArgumentCaptor.forClass(char[].class);
        verify(credentials, times(1)).configurePassword(any(), any(), password.capture());
        assertArrayEquals(new char[3], password.getValue());
        verifyNoMoreInteractions(credentials);
    }

    private static Stream<Arguments> invalidBodies() {
        return Stream.of(
            Arguments.of("malformed secret token", "{\"password\":SYNTHETIC_MARKER}"),
            Arguments.of("missing password", BODY.replace(",\"password\":\" \\u8bd5 \"", "")),
            Arguments.of("null root", "null"),
            Arguments.of("duplicate property", BODY.replace("\"port\":22", "\"port\":22,\"port\":23")),
            Arguments.of("unknown property", BODY.substring(0, BODY.length() - 1) + ",\"unexpected\":1}"),
            Arguments.of("another root value", BODY + "{}"),
            Arguments.of("numeric string", BODY.replace("\"port\":22", "\"port\":\"22\"")),
            Arguments.of("floating point integer", BODY.replace("\"port\":22", "\"port\":22.1")),
            Arguments.of("invalid endpoint", BODY.replace("example.test", " "))
        );
    }

    private record Fixture(MockMvc mvc, MockMvc unfiltered, SshCredentialManagement credentials) {
    }
}
