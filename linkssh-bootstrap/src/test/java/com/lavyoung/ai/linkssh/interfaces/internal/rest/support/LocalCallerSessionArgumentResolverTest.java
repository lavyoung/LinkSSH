package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.ServletWebRequest;

import java.lang.reflect.Method;
import java.security.Principal;
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 UUID 解析复用后可信 Principal 的大小写规则与认证拒绝契约。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class LocalCallerSessionArgumentResolverTest {

    private final LocalCallerSessionArgumentResolver resolver = new LocalCallerSessionArgumentResolver();

    @Test
    void onlyCallerSessionParametersAreSupported() throws Exception {
        Method method = getClass().getDeclaredMethod("endpoint", CallerSession.class, String.class);
        assertTrue(resolver.supportsParameter(new MethodParameter(method, 0)));
        assertFalse(resolver.supportsParameter(new MethodParameter(method, 1)));
    }

    @Test
    void authenticatedPrincipalKeepsCaseCompatibilityAndIgnoresRequestFields() throws Exception {
        UUID expected = UUID.fromString("e5884b1c-630e-47bb-9a77-3ab73051f2e3");
        for (String identity : new String[]{expected.toString(), expected.toString().toUpperCase(Locale.ROOT)}) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setUserPrincipal(() -> identity);
            request.setParameter("callerSessionId", UUID.randomUUID().toString());
            request.addHeader("X-Caller-Session", UUID.randomUUID().toString());
            assertEquals(expected, CallerSession.fromLocalPrincipal(request.getUserPrincipal()).orElseThrow().sessionId());
            assertEquals(expected, resolve(request).sessionId());
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
        "1-1-1-1-1", "not-a-principal", "e5884b1c630e47bb9a773ab73051f2e3",
        "e5884b1c-630e-47bb-9a77-3ab73051f2e3 ",
        "z5884b1c-630e-47bb-9a77-3ab73051f2e3"
    })
    void malformedIdentityUsesTheExistingAuthenticationFailure(String identity) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setUserPrincipal(() -> identity);
        assertTrue(CallerSession.fromLocalPrincipal(request.getUserPrincipal()).isEmpty());
        LocalCallerSessionArgumentResolver.SessionRequiredException failure = assertThrows(
            LocalCallerSessionArgumentResolver.SessionRequiredException.class, () -> resolve(request));
        assertEquals("An authenticated local API session is required.", failure.getMessage());
        assertNull(failure.getCause());
    }

    @Test
    void absentPrincipalCannotBeReplacedByAnInputParameter() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter("callerSessionId", UUID.randomUUID().toString());
        assertTrue(CallerSession.fromLocalPrincipal(null).isEmpty());
        assertThrows(LocalCallerSessionArgumentResolver.SessionRequiredException.class, () -> resolve(request));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void principalReadFailureIsNotMisclassifiedAsAnInvalidIdentity(boolean throughMvc) {
        IllegalStateException cause = new IllegalStateException("Synthetic Principal dependency cause");
        IllegalArgumentException raw = new IllegalArgumentException("Synthetic Principal read failure", cause);
        IllegalStateException cleanup = new IllegalStateException("Synthetic Principal cleanup failure");
        raw.addSuppressed(cleanup);
        Principal unavailable = () -> {
            throw raw;
        };
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setUserPrincipal(unavailable);
        IllegalArgumentException observed = assertThrows(IllegalArgumentException.class, () -> {
            if (throughMvc) {
                resolve(request);
            } else {
                CallerSession.fromLocalPrincipal(unavailable);
            }
        });
        assertSame(raw, observed);
        assertSame(cause, observed.getCause());
        assertArrayEquals(new Throwable[]{cleanup}, observed.getSuppressed());
    }

    @Test
    void callerSessionRejectsMissingIdentityAndKeepsObjectTextRedacted() {
        assertThrows(NullPointerException.class, () -> new CallerSession(null));
        UUID identity = UUID.randomUUID();
        CallerSession session = CallerSession.fromLocalPrincipal(() -> identity.toString()).orElseThrow();
        assertEquals(identity, session.sessionId());
        assertEquals("CallerSession[redacted]", session.toString());
        assertFalse(session.toString().contains(identity.toString()));
    }

    private CallerSession resolve(MockHttpServletRequest request) throws Exception {
        Method method = getClass().getDeclaredMethod("endpoint", CallerSession.class, String.class);
        return assertInstanceOf(CallerSession.class,
            resolver.resolveArgument(new MethodParameter(method, 0), null, new ServletWebRequest(request), null));
    }

    private void endpoint(CallerSession caller, String unrelated) {
    }
}
