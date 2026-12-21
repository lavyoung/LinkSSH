package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConfigurePasswordRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.ProblemHttpConfiguration;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.RequestProblemAdvice;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.server.ContentTooLargeException;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 使用真实 MVC 请求结束流程验证已交付密码请求的清理，不访问凭据存储或网络。
 */
class ConfigurePasswordRequestBodyAdviceTest {
    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;
    private CaptureAdvice capture;
    private FixtureController fixture;

    @BeforeEach
    void startMvc() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(MvcConfiguration.class, FixtureController.class, CaptureAdvice.class,
            ConfigurePasswordRequestBodyAdvice.class, ProblemHttpConfiguration.class, RequestProblemAdvice.class);
        context.refresh();
        capture = context.getBean(CaptureAdvice.class);
        fixture = context.getBean(FixtureController.class);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void closeMvc() {
        context.close();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void shouldCloseAtNormalRequestCompletion() throws Exception {
        mvc.perform(request("normal")).andExpect(status().isNoContent());
        assertEquals(1, fixture.calls);
        assertClosed(capture.delivered);
    }

    @Test
    void shouldCloseWhenALaterArgumentPreventsControllerInvocation() throws Exception {
        mvc.perform(request("late")).andExpect(status().isBadRequest());
        assertEquals(0, fixture.calls);
        assertClosed(capture.delivered);
    }

    @Test
    void shouldCloseWithoutReplacingAnApplicationFailure() {
        var failure = assertThrows(ServletException.class, () -> mvc.perform(request("failure")));
        assertSame(fixture.failure, failure.getCause());
        assertEquals(1, fixture.calls);
        assertClosed(capture.delivered);
    }

    @Test
    void shouldAllowEarlyControllerCleanupAndTheCompletionCallback() throws Exception {
        mvc.perform(request("early")).andExpect(status().isNoContent());
        assertEquals(1, fixture.calls);
        assertClosed(capture.delivered);
    }

    @Test
    void shouldCloseImmediatelyWhenCleanupCannotBeRegistered() {
        RequestContextHolder.resetRequestAttributes();
        var request = ConfigurePasswordRequest.fromJson("example.test", 22, "operator", new char[0]);
        try {
            assertThrows(IllegalStateException.class, () ->
                new ConfigurePasswordRequestBodyAdvice().afterBodyRead(request, null, null, null, null));
            assertClosed(request);
        } finally {
            request.close();
        }
    }

    @Test
    void shouldAcceptValidJsonAtTheExact64KiBByteLimit() throws Exception {
        mvc.perform(request("normal").content(paddedBody(64 * 1024)))
            .andExpect(status().isNoContent());
        assertEquals(1, fixture.calls);
        assertClosed(capture.delivered);
    }

    @ParameterizedTest
    @CsvSource({"zh-CN,请求体过大", "en-US,Request body too large"})
    void shouldRejectOneExcessByteWithLocalizedProblemDespiteASmallDeclaredLength(
        String language, String title) throws Exception {
        mvc.perform(request("normal").content(paddedBody(64 * 1024 + 1))
                .header("Content-Length", "1").header("Accept-Language", language))
            .andExpect(status().is(413))
            .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
            .andExpect(header().string("Content-Language", language))
            .andExpect(jsonPath("$.code").value("REQUEST.BODY_TOO_LARGE"))
            .andExpect(jsonPath("$.title").value(title));
        assertEquals(0, fixture.calls);
        assertNull(capture.delivered);
    }

    @Test
    void shouldKeepMalformedJsonFailureSafeAndPreventControllerInvocation() throws Exception {
        var response = mvc.perform(request("normal")
                .content("{\"password\":\"SYNTHETIC_MARKER\","))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("REQUEST.BODY_INVALID"))
            .andReturn().getResponse();
        assertFalse(response.getContentAsString().contains("SYNTHETIC_MARKER"));
        assertEquals(0, fixture.calls);
        assertNull(capture.delivered);
    }

    @Test
    void shouldClearOwnedBodyBufferAtRequestCompletionWithoutALengthHeader() throws Exception {
        var attributes = new ServletRequestAttributes(new MockHttpServletRequest());
        RequestContextHolder.setRequestAttributes(attributes);
        var input = new TrackedInput(paddedBody(256));
        try {
            var message = new MockHttpInputMessage(input);
            assertEquals(-1, message.getHeaders().getContentLength());
            var bounded = new ConfigurePasswordRequestBodyAdvice().beforeBodyRead(message, null, null, null);
            assertEquals('{', bounded.getBody().read());
            assertEquals('{', input.destination[0]);
            attributes.requestCompleted();
            assertZeroed(input.destination);
        } finally {
            attributes.requestCompleted();
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void shouldClearBodyBufferImmediatelyOnOverflowOrRegistrationFailure() {
        var advice = new ConfigurePasswordRequestBodyAdvice();
        var oversized = new TrackedInput(paddedBody(64 * 1024 + 1));
        assertThrows(ContentTooLargeException.class, () ->
            advice.beforeBodyRead(new MockHttpInputMessage(oversized), null, null, null));
        assertZeroed(oversized.destination);

        RequestContextHolder.resetRequestAttributes();
        var valid = new TrackedInput(paddedBody(256));
        assertThrows(IllegalStateException.class, () ->
            advice.beforeBodyRead(new MockHttpInputMessage(valid), null, null, null));
        assertZeroed(valid.destination);
    }

    @Test
    void shouldClearPartiallyReadBufferAndPreserveTheIoFailure() {
        var failure = new IOException("synthetic transport failure");
        byte[][] destination = new byte[1][];
        InputStream input = new InputStream() {
            @Override
            public int read() throws IOException {
                throw failure;
            }

            @Override
            public int readNBytes(byte[] buffer, int offset, int length) throws IOException {
                destination[0] = buffer;
                Arrays.fill(buffer, (byte) 53);
                throw failure;
            }
        };
        var actual = assertThrows(IOException.class, () -> new ConfigurePasswordRequestBodyAdvice()
            .beforeBodyRead(new MockHttpInputMessage(input), null, null, null));
        assertSame(failure, actual);
        assertZeroed(destination[0]);
    }

    @Test
    void shouldNotApplyThePasswordLimitToAnotherRequestType() throws Exception {
        mvc.perform(post("/__test/password/ordinary").contentType("application/json")
                .content("{\"value\":\"" + "x".repeat(64 * 1024 + 1) + "\"}"))
            .andExpect(status().isNoContent());
        assertEquals(1, fixture.calls);
        assertNull(capture.delivered);
    }

    private static byte[] paddedBody(int size) {
        byte[] prefix = "{\"hostname\":\"example.test\",\"port\":22,\"username\":\"operator\",\"password\":\"\"}"
            .getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[size];
        Arrays.fill(body, (byte) ' ');
        System.arraycopy(prefix, 0, body, 0, prefix.length);
        return body;
    }

    private static void assertZeroed(byte[] body) {
        assertNotNull(body);
        assertArrayEquals(new byte[body.length], body);
    }

    private static class TrackedInput extends ByteArrayInputStream {
        byte[] destination;

        TrackedInput(byte[] body) {
            super(body);
        }

        @Override
        public int readNBytes(byte[] target, int offset, int length) {
            destination = target;
            return super.readNBytes(target, offset, length);
        }
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String name) {
        return post("/__test/password/" + name).contentType("application/json").content("""
            {"hostname":"example.test","port":22,"username":"operator","password":""}
            """);
    }

    private static void assertClosed(ConfigurePasswordRequest request) {
        assertNotNull(request, "正文应已成功交付给 MVC");
        assertThrows(IllegalStateException.class, request::copyPassword);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class MvcConfiguration {
    }

    @ControllerAdvice
    static class CaptureAdvice extends RequestBodyAdviceAdapter {
        ConfigurePasswordRequest delivered;

        @Override
        public boolean supports(MethodParameter parameter, Type targetType,
                                Class<? extends HttpMessageConverter<?>> converterType) {
            return parameter.getParameterType() == ConfigurePasswordRequest.class;
        }

        @Override
        public Object afterBodyRead(Object body, HttpInputMessage input, MethodParameter parameter,
                                    Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
            delivered = (ConfigurePasswordRequest) body;
            return body;
        }
    }

    @RestController
    static class FixtureController {
        int calls;
        final IllegalStateException failure = new IllegalStateException("synthetic application failure");

        record OrdinaryRequest(String value) {
        }

        @PostMapping("/__test/password/ordinary")
        ResponseEntity<Void> ordinary(@RequestBody OrdinaryRequest request) {
            calls++;
            return ResponseEntity.noContent().build();
        }

        @PostMapping("/__test/password/normal")
        ResponseEntity<Void> normal(@RequestBody ConfigurePasswordRequest request) {
            calls++;
            return ResponseEntity.noContent().build();
        }

        @PostMapping("/__test/password/late")
        ResponseEntity<Void> late(@RequestBody ConfigurePasswordRequest request, @RequestParam("required") int required) {
            calls++;
            return ResponseEntity.noContent().build();
        }

        @PostMapping("/__test/password/failure")
        ResponseEntity<Void> failure(@RequestBody ConfigurePasswordRequest request) {
            calls++;
            throw failure;
        }

        @PostMapping("/__test/password/early")
        ResponseEntity<Void> early(@RequestBody ConfigurePasswordRequest request) {
            calls++;
            request.close();
            return ResponseEntity.noContent().build();
        }
    }
}
