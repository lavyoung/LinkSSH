package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.HttpProblemDefinition;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.LocalApiHttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.host.HostHttpProblems;
import com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证真实资源、统一响应和过滤器输出，包含并发语言隔离及资源完整性。
 */
class HttpProblemsTest {
    private final HttpProblems problems = HttpProblemTestSupport.httpProblems();

    @AfterEach
    void clearLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @ParameterizedTest
    @CsvSource({"zh-CN,zh-CN,主机不存在", "en-US,en-US,Host not found"})
    void shouldResolveCompleteResponseWithoutChangingItsCode(String language, String tag, String title) {
        LocaleContextHolder.setLocale(Locale.forLanguageTag(language));
        var response = problems.response(HostHttpProblems.NOT_FOUND);
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        assertEquals(tag, response.getHeaders().getFirst(HttpHeaders.CONTENT_LANGUAGE));
        assertTrue(response.getHeaders().getVary().contains(HttpHeaders.ACCEPT_LANGUAGE));
        assertEquals(title, response.getBody().getTitle());
        assertEquals("HOST.NOT_FOUND", response.getBody().getProperties().get("code"));
        assertNull(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL));
        assertNull(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE));
    }

    @Test
    void shouldCreateIndependentResponsesAndPreserveSafeExtensions() {
        var first = problems.create(HostHttpProblems.NOT_FOUND);
        first.setProperty("requestId", "synthetic-request");
        first.setTitle("Changed response only");
        var next = problems.response(HostHttpProblems.NOT_FOUND);
        assertNotSame(first, next.getBody());
        assertNotEquals(first.getTitle(), next.getBody().getTitle());
        assertFalse(next.getBody().getProperties().containsKey("requestId"));
        ResponseEntity<ProblemDetail> extended = problems.responseBuilder(first)
            .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
        assertEquals("synthetic-request", extended.getBody().getProperties().get("requestId"));
        assertEquals("no-store", extended.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL));
    }

    @ParameterizedTest
    @CsvSource({"en-GB,en-US", "en,en-US", "zh-TW,zh-CN", "fr-FR,zh-CN",
        "'en-US;q=0.4,zh-CN;q=0.9',zh-CN", "'fr-FR;q=1,en-US;q=0.8',en-US"})
    void shouldResolveLanguageBeforeMvcWithoutLosingCorsHeaders(String accept, String expected) throws Exception {
        LocaleContextHolder.setLocale(Locale.JAPANESE); // Caller thread must not control filter language.
        var request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.ACCEPT_LANGUAGE, accept);
        var response = new MockHttpServletResponse();
        response.addHeader(HttpHeaders.VARY, "Origin");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        problems.write(LocalApiHttpProblems.UNAUTHORIZED, request, response);
        assertEquals(401, response.getStatus());
        assertEquals(expected, response.getHeader(HttpHeaders.CONTENT_LANGUAGE));
        assertEquals("no-store", response.getHeader(HttpHeaders.CACHE_CONTROL));
        assertTrue(response.getHeaders(HttpHeaders.VARY).contains("Origin"));
        assertTrue(response.getHeaders(HttpHeaders.VARY).contains(HttpHeaders.ACCEPT_LANGUAGE));
        var json = JsonMapper.builder().build().readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertEquals("LOCAL_API.UNAUTHORIZED", json.get("code").asString());
        assertEquals(401, json.get("status").asInt());
        assertFalse(json.has("properties"), "ProblemDetail properties must be flat");
    }

    @Test
    void shouldUseChineseWithoutLanguageAndAvoidRewritingCommittedResponse() throws Exception {
        var response = new MockHttpServletResponse();
        problems.write(HostHttpProblems.NOT_FOUND, new MockHttpServletRequest(), response);
        assertEquals("zh-CN", response.getHeader(HttpHeaders.CONTENT_LANGUAGE));
        response.flushBuffer();
        String before = response.getContentAsString();
        problems.write(LocalApiHttpProblems.UNAUTHORIZED, new MockHttpServletRequest(), response);
        assertEquals(before, response.getContentAsString());
        assertEquals(404, response.getStatus());
    }

    @Test
    void shouldReturnSafeFallbackForMissingKeys() {
        HttpProblemDefinition missing = new TestDefinition(HttpStatus.CONFLICT, "TEST.MISSING");
        var response = problems.response(missing);
        assertEquals("请求失败", response.getBody().getTitle());
        assertEquals("TEST.MISSING", response.getBody().getProperties().get("code"));
        assertFalse(response.getBody().getDetail().contains("problems."));
    }

    @Test
    void shouldKeepConcurrentLanguagesAndMutableBodiesIndependent() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<java.util.concurrent.Future<?>>();
            for (int index = 0; index < 100; index++) {
                boolean english = index % 2 == 0;
                results.add(executor.submit(() -> {
                    try {
                        LocaleContextHolder.setLocale(english ? Locale.US : Locale.SIMPLIFIED_CHINESE);
                        var response = problems.response(HostHttpProblems.NOT_FOUND);
                        assertEquals(english ? "Host not found" : "主机不存在", response.getBody().getTitle());
                        response.getBody().setTitle("This response only");
                    } finally {
                        LocaleContextHolder.resetLocaleContext();
                    }
                }));
            }
            for (var result : results) result.get();
        }
    }

    @Test
    void shouldHaveUniqueCodesAndCompleteMatchingResourceKeySets() throws Exception {
        Set<String> codes = new HashSet<>();
        Set<String> expected = new HashSet<>(Set.of("problems.generic.title", "problems.generic.detail"));
        for (String name : List.of("com.lavyoung.ai.linkssh.interfaces.LocalApiHttpProblems",
            "com.lavyoung.ai.linkssh.interfaces.internal.rest.host.HostHttpProblems",
            "com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshHttpProblems",
            "com.lavyoung.ai.linkssh.interfaces.internal.rest.support.RequestHttpProblems")) {
            for (Object value : Class.forName(name).getEnumConstants()) {
                HttpProblemDefinition definition = (HttpProblemDefinition) value;
                assertTrue(codes.add(definition.code()), "Duplicated code: " + definition.code());
                expected.add(definition.titleKey());
                expected.add(definition.detailKey());
                LocaleContextHolder.setLocale(Locale.US);
                assertEquals(definition.code(), problems.response(definition).getBody().getProperties().get("code"));
            }
        }
        for (String suffix : List.of("", "_zh_CN", "_en_US")) {
            Properties resource = new Properties();
            try (InputStream input = getClass().getResourceAsStream("/i18n/problems" + suffix + ".properties")) {
                assertNotNull(input);
                resource.load(new InputStreamReader(input, StandardCharsets.UTF_8));
            }
            assertEquals(expected, resource.stringPropertyNames());
            assertTrue(resource.values().stream().allMatch(value -> !value.toString().isBlank()));
        }
    }

    @Test
    void shouldRejectInvalidDefinitionsAndBodies() {
        assertThrows(NullPointerException.class, () -> problems.create(null));
        assertThrows(NullPointerException.class, () -> problems.response(null));
        assertThrows(IllegalArgumentException.class, () -> problems.response(new TestDefinition(HttpStatus.OK, "TEST.INVALID")));
        assertThrows(IllegalArgumentException.class, () -> problems.response(new TestDefinition(HttpStatus.CONFLICT, "invalid")));
        assertThrows(IllegalArgumentException.class, () -> problems.responseBuilder(ProblemDetail.forStatus(200)));
    }

    private record TestDefinition(HttpStatus status, String code) implements HttpProblemDefinition { }
}
