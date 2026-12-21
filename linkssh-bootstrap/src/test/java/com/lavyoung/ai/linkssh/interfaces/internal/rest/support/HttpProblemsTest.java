package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证公共问题响应的状态一致性、请求隔离和扩展能力。
 *
 * <p>只验证组件契约，不替代实际 Controller、认证过滤器及 MVC 装配测试。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class HttpProblemsTest {

    @Test
    void shouldReturnCompleteResponseFromDefinition() {
        var spec = new HttpProblemSpec(HttpStatus.CONFLICT, "EXECUTION.CONFIGURATION_REQUIRED",
            "Configuration required", "Complete the host configuration.");

        ResponseEntity<ProblemDetail> response = HttpProblems.response(spec);

        assertEquals(spec.status(), response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        ProblemDetail body = response.getBody();
        assertNotNull(body);
        assertEquals(spec.status().value(), body.getStatus());
        assertEquals(spec.title(), body.getTitle());
        assertEquals(spec.detail(), body.getDetail());
        assertEquals(spec.code(), body.getProperties().get("code"));
        assertNull(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL));
        assertNull(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE));
    }

    @Test
    void shouldReuseDefinitionWithoutSharingMutableResponseState() {
        var spec = new HttpProblemSpec(HttpStatus.CONFLICT, "EXECUTION.CONFIGURATION_REQUIRED",
            "Configuration required", "Complete the host configuration.");
        ProblemDetail extended = HttpProblems.create(spec);
        extended.setProperty("credentialRequired", true);
        extended.setTitle("Changed response title");
        var first = HttpProblems.response(spec);
        var second = HttpProblems.response(spec);

        assertNotSame(extended, first.getBody());
        assertNotSame(first.getBody(), second.getBody());
        assertEquals("Configuration required", spec.title());
        assertEquals(spec.title(), first.getBody().getTitle());
        assertFalse(first.getBody().getProperties().containsKey("credentialRequired"));
        first.getBody().setProperty("firstResponseOnly", true);
        assertFalse(second.getBody().getProperties().containsKey("firstResponseOnly"));
    }

    @Test
    void shouldSupportSafeExtensionsForDefinedProblem() {
        var spec = new HttpProblemSpec(HttpStatus.CONFLICT, "EXECUTION.CONFIGURATION_REQUIRED",
            "Configuration required", "Complete the host configuration.");
        ProblemDetail problem = HttpProblems.create(spec);
        problem.setProperty("credentialRequired", true);

        ResponseEntity<ProblemDetail> response = HttpProblems.responseBuilder(problem)
            .header(HttpHeaders.CACHE_CONTROL, "no-store").build();

        assertEquals(spec.status(), response.getStatusCode());
        assertEquals(spec.code(), response.getBody().getProperties().get("code"));
        assertEquals(true, response.getBody().getProperties().get("credentialRequired"));
        assertEquals("no-store", response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL));
    }

    @Test
    void shouldRejectIncompleteDefinitionBeforeItCanBeUsedByAnEndpoint() {
        assertThrows(NullPointerException.class, () -> new HttpProblemSpec(null, "HOST.NOT_FOUND", "Missing", "Host is missing."));
        assertThrows(NullPointerException.class, () -> new HttpProblemSpec(HttpStatus.NOT_FOUND, null, "Missing", "Host is missing."));
        assertThrows(NullPointerException.class, () -> new HttpProblemSpec(HttpStatus.NOT_FOUND, "HOST.NOT_FOUND", null, "Host is missing."));
        assertThrows(NullPointerException.class, () -> new HttpProblemSpec(HttpStatus.NOT_FOUND, "HOST.NOT_FOUND", "Missing", null));
        assertThrows(NullPointerException.class, () -> HttpProblems.create(null));
        assertThrows(NullPointerException.class, () -> HttpProblems.response(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n"})
    void shouldRejectBlankDefinitionTextAndParameterBasedTextConsistently(String text) {
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(
            HttpStatus.NOT_FOUND, "HOST.NOT_FOUND", text, "Host is missing."));
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(
            HttpStatus.NOT_FOUND, "HOST.NOT_FOUND", "Missing", text));
        assertThrows(IllegalArgumentException.class, () -> HttpProblems.create(
            HttpStatus.NOT_FOUND, text, "Host is missing."));
        assertThrows(IllegalArgumentException.class, () -> HttpProblems.create(
            HttpStatus.NOT_FOUND, "Missing", text));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 409, 422, 503})
    void shouldBindHttpStatusAndBodyWithoutLosingCode(int status) {
        ProblemDetail problem = HttpProblems.create(HttpStatus.valueOf(status),
            "Operation rejected", "The operation could not be completed.", "EXECUTION.OPERATION_REJECTED");

        ResponseEntity<ProblemDetail> response = HttpProblems.responseBuilder(problem).build();

        assertEquals(status, response.getStatusCode().value());
        assertSame(problem, response.getBody());
        assertEquals(status, response.getBody().getStatus());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        assertEquals("EXECUTION.OPERATION_REJECTED", response.getBody().getProperties().get("code"));
    }

    @Test
    void shouldKeepResponsesIndependentAcrossCalls() {
        ProblemDetail first = HttpProblems.create(HttpStatus.CONFLICT,
            "Configuration required", "Complete the host configuration.", "EXECUTION.CONFIGURATION_REQUIRED");
        ProblemDetail second = HttpProblems.create(HttpStatus.CONFLICT,
            "Configuration required", "Complete the host configuration.", "EXECUTION.CONFIGURATION_REQUIRED");

        first.setProperty("credentialRequired", true);
        first.setTitle("Changed for the first response");

        assertNotSame(first, second);
        assertEquals("Configuration required", second.getTitle());
        assertFalse(second.getProperties().containsKey("credentialRequired"));
    }

    @Test
    void shouldPreserveSafeExtensionsAndCallerHeadersWithoutChoosingCachePolicy() {
        ProblemDetail problem = HttpProblems.create(HttpStatus.UNAUTHORIZED,
            "Authentication required", "An authenticated session is required.", "LOCAL_API.UNAUTHORIZED");
        problem.setProperty("requestId", "synthetic-request");

        ResponseEntity<ProblemDetail> response = HttpProblems.responseBuilder(problem)
            .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .build();

        assertEquals("Bearer", response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE));
        assertEquals("no-store", response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL));
        assertEquals("synthetic-request", response.getBody().getProperties().get("requestId"));

        ResponseEntity<ProblemDetail> withoutPolicy = HttpProblems.responseBuilder(problem).build();
        assertNull(withoutPolicy.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL));
        assertNull(withoutPolicy.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE));
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 302})
    void shouldRejectNonErrorStatusesAtBothConstructionEntries(int status) {
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(
            HttpStatus.valueOf(status), "HOST.NOT_FOUND", "Invalid status", "This is a programming error."));
        assertThrows(IllegalArgumentException.class, () -> HttpProblems.create(
            HttpStatus.valueOf(status), "Invalid status", "This is a programming error."));
        assertThrows(IllegalArgumentException.class, () ->
            HttpProblems.responseBuilder(ProblemDetail.forStatus(status)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "EXECUTION", "execution.FAILURE", "EXECUTION.failure",
        "EXECUTION.FAILURE ", "EXECUTION.FAILURE\n", "EXECUTION..FAILURE"})
    void shouldRejectCodesThatTheClientCannotRecognize(String code) {
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(
            HttpStatus.CONFLICT, code, "Operation rejected", "The operation could not be completed."));
        assertThrows(IllegalArgumentException.class, () -> HttpProblems.create(
            HttpStatus.CONFLICT, "Operation rejected", "The operation could not be completed.", code));
    }

    @Test
    void shouldAcceptTheCodeLengthLimitAndRejectOverflow() {
        String longestCode = "EXECUTION." + "A".repeat(118);

        ProblemDetail accepted = HttpProblems.create(HttpStatus.CONFLICT,
            "Operation rejected", "The operation could not be completed.", longestCode);

        assertEquals(128, longestCode.length());
        assertEquals(longestCode, accepted.getProperties().get("code"));
        assertEquals(longestCode, new HttpProblemSpec(HttpStatus.CONFLICT, longestCode,
            "Operation rejected", "The operation could not be completed.").code());
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(
            HttpStatus.CONFLICT, longestCode + "A", "Operation rejected", "The operation could not be completed."));
        assertThrows(IllegalArgumentException.class, () -> HttpProblems.create(
            HttpStatus.CONFLICT, "Operation rejected", "The operation could not be completed.", longestCode + "A"));
    }
}
