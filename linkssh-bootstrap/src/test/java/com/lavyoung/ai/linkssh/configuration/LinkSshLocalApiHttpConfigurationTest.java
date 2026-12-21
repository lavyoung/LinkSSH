package com.lavyoung.ai.linkssh.configuration;

import com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.Ordered;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证部署白名单绑定及 Servlet 注册，不读取真实 stdin 或访问个人数据目录。 */
class LinkSshLocalApiHttpConfigurationTest {

    @Test
    void shouldRemainInactiveOutsideLocalWindowsProfile() {
        try (var context = new AnnotationConfigApplicationContext(LinkSshLocalApiHttpConfiguration.class)) {
            assertTrue(context.getBeansOfType(FilterRegistrationBean.class).isEmpty());
            assertTrue(context.getBeansOfType(Filter.class).isEmpty());
        }
    }

    @Test
    void shouldRegisterExactlyOneRequestFilterWithRequiredServletSettings() throws Exception {
        try (var context = context("http://localhost:1420,http://127.0.0.1:1420")) {
            context.refresh();
            var registrations = context.getBeansOfType(FilterRegistrationBean.class);
            assertEquals(1, registrations.size());
            assertTrue(context.getBeansOfType(Filter.class).isEmpty(), "No second auto-registered Filter Bean");
            var registration = registrations.values().iterator().next();
            assertInstanceOf(LinkSshLocalApiFilter.class, registration.getFilter());
            assertEquals(Ordered.HIGHEST_PRECEDENCE + 10, registration.getOrder());
            var servlet = mock(ServletContext.class);
            var dynamic = mock(FilterRegistration.Dynamic.class);
            when(servlet.addFilter("linkSshLocalApiFilter", registration.getFilter())).thenReturn(dynamic);
            registration.onStartup(servlet);
            verify(servlet, times(1)).addFilter("linkSshLocalApiFilter", registration.getFilter());
            verify(dynamic).addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST), false, "/*");
            verify(dynamic).setAsyncSupported(true);
        }
    }

    @Test
    void shouldBindBothConfiguredOriginsAndKeepPreflightOutsideAuthentication() throws Exception {
        try (var context = context("http://localhost:1420,http://127.0.0.1:1420")) {
            context.refresh();
            var filter = context.getBean(FilterRegistrationBean.class).getFilter();
            for (String origin : new String[] {"http://localhost:1420", "http://127.0.0.1:1420"}) {
                var request = new MockHttpServletRequest("OPTIONS", "/api/hosts");
                request.setRemoteAddr("127.0.0.1");
                request.setLocalAddr("127.0.0.1");
                request.setLocalPort(8081);
                request.addHeader("Host", "127.0.0.1:8081");
                request.addHeader("Origin", origin);
                request.addHeader("Access-Control-Request-Method", "POST");
                request.addHeader("Access-Control-Request-Headers", "authorization,content-type");
                var response = new MockHttpServletResponse();
                var called = new AtomicBoolean();
                filter.doFilter(request, response, (incoming, outgoing) -> called.set(true));
                assertEquals(200, response.getStatus());
                assertEquals(origin, response.getHeader("Access-Control-Allow-Origin"));
                assertFalse(called.get());
            }
            verifyNoInteractions(context.getBean(LinkSshLocalApiSession.class));
        }
    }

    @Test
    void shouldFailStartupWhenRequiredOriginPropertyIsMissing() {
        try (var context = context(null)) {
            assertThrows(BeanCreationException.class, context::refresh);
        }
    }

    @Test
    void shouldFailStartupForWildcardNullOrBlankOrigins() {
        for (String invalid : new String[] {"*", "null", " ", "http://localhost:1420,*"}) {
            try (var context = context(invalid)) {
                assertThrows(BeanCreationException.class, context::refresh);
            }
        }
    }

    @Test
    void shouldAllowPackagedWindowsPreflightFromActualDeploymentConfiguration() throws Exception {
        var session = mock(LinkSshLocalApiSession.class);
        try (var context = packagedContext(session)) {
            context.refresh();
            var filter = context.getBean(FilterRegistrationBean.class).getFilter();
            var request = packagedRequest("OPTIONS", "http://tauri.localhost");
            request.addHeader("Access-Control-Request-Method", "POST");
            request.addHeader("Access-Control-Request-Headers", "authorization,content-type");
            var response = new MockHttpServletResponse();
            var called = new AtomicBoolean();

            filter.doFilter(request, response, (incoming, outgoing) -> called.set(true));

            assertEquals(200, response.getStatus());
            assertEquals("http://tauri.localhost", response.getHeader("Access-Control-Allow-Origin"));
            assertFalse(called.get());
            verifyNoInteractions(session);
        }
    }

    @Test
    void shouldStillAuthenticatePackagedRequestsWithActualDeploymentConfiguration() throws Exception {
        byte[] token = new byte[32];
        Arrays.fill(token, (byte) 0x56);
        try (var session = testSession(token);
             var context = packagedContext(session)) {
            context.refresh();
            var filter = context.getBean(FilterRegistrationBean.class).getFilter();
            for (String authorization : new String[] {"", "Bearer " + "0".repeat(64)}) {
                var request = packagedRequest("GET", "http://tauri.localhost");
                if (!authorization.isEmpty()) request.addHeader("Authorization", authorization);
                var response = new MockHttpServletResponse();
                var called = new AtomicBoolean();

                filter.doFilter(request, response, (incoming, outgoing) -> called.set(true));

                assertEquals(401, response.getStatus());
                assertEquals("http://tauri.localhost", response.getHeader("Access-Control-Allow-Origin"));
                assertEquals("Bearer", response.getHeader("WWW-Authenticate"));
                assertFalse(called.get());
                assertTrue(response.getContentAsString().contains("LOCAL_API.UNAUTHORIZED"));
            }

            var request = packagedRequest("GET", "http://tauri.localhost");
            request.addHeader("Authorization", "Bearer " + HexFormat.of().formatHex(token));
            var response = new MockHttpServletResponse();
            var identity = new AtomicReference<String>();
            filter.doFilter(request, response, (incoming, outgoing) ->
                    identity.set(((HttpServletRequest) incoming).getUserPrincipal().getName()));

            assertEquals(200, response.getStatus());
            assertNotNull(identity.get());
            assertDoesNotThrow(() -> UUID.fromString(identity.get()));
            assertEquals("http://tauri.localhost", response.getHeader("Access-Control-Allow-Origin"));
            assertEquals("no-store", response.getHeader("Cache-Control"));
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    @Test
    void shouldRejectUnlistedPackagedOriginsBeforeAuthentication() throws Exception {
        var session = mock(LinkSshLocalApiSession.class);
        try (var context = packagedContext(session)) {
            context.refresh();
            var filter = context.getBean(FilterRegistrationBean.class).getFilter();
            for (String origin : new String[] {"null", "http://tauri.localhost.attacker.invalid",
                    "https://tauri.localhost", "http://tauri.localhost:1420", "http://tauri.localhost/"}) {
                for (String method : new String[] {"GET", "OPTIONS"}) {
                    var request = packagedRequest(method, origin);
                    if (method.equals("OPTIONS")) {
                        request.addHeader("Access-Control-Request-Method", "POST");
                        request.addHeader("Access-Control-Request-Headers", "authorization,content-type");
                    }
                    var response = new MockHttpServletResponse();
                    var called = new AtomicBoolean();
                    filter.doFilter(request, response, (incoming, outgoing) -> called.set(true));

                    assertEquals(403, response.getStatus());
                    assertNull(response.getHeader("Access-Control-Allow-Origin"));
                    assertFalse(called.get());
                }
            }
            verifyNoInteractions(session);
        }
    }

    private static MockHttpServletRequest packagedRequest(String method, String origin) {
        var request = new MockHttpServletRequest(method, "/api/hosts");
        request.setRemoteAddr("127.0.0.1");
        request.setLocalAddr("127.0.0.1");
        request.setLocalPort(49153);
        request.addHeader("Host", "127.0.0.1:49153");
        request.addHeader("Origin", origin);
        return request;
    }

    private static AnnotationConfigApplicationContext packagedContext(LinkSshLocalApiSession session) throws IOException {
        var context = context(null, session);
        var sources = new YamlPropertySourceLoader().load("local-windows",
                new ClassPathResource("application-local-windows.yml"));
        sources.forEach(source -> context.getEnvironment().getPropertySources().addLast(source));
        return context;
    }

    private static LinkSshLocalApiSession testSession(byte[] token) throws IOException, InterruptedException {
        byte[] frame = ByteBuffer.allocate(37).putInt(0x4C534153).put((byte) 1).put(token).array();
        try (var input = new ByteArrayInputStream(frame)) {
            return LinkSshLocalApiSessionInput.readWithin(input, Duration.ofMinutes(5),
                    Clock.systemUTC(), Duration.ofSeconds(2));
        } finally {
            Arrays.fill(frame, (byte) 0);
        }
    }

    private static AnnotationConfigApplicationContext context(String origins) {
        return context(origins, mock(LinkSshLocalApiSession.class));
    }

    private static AnnotationConfigApplicationContext context(String origins, LinkSshLocalApiSession session) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("local-windows");
        // 补齐 Boot 的严格占位符解析和逗号集合转换，避免轻量容器偏离真实装配。
        context.registerBean(PropertySourcesPlaceholderConfigurer.class, PropertySourcesPlaceholderConfigurer::new);
        context.getBeanFactory().setConversionService(new DefaultConversionService());
        if (origins != null) {
            context.getEnvironment().getPropertySources().addFirst(new MockPropertySource()
                    .withProperty("linkssh.local-api.allowed-origins", origins));
        }
        context.registerBean(LinkSshLocalApiSession.class, () -> session);
        context.register(LinkSshLocalApiHttpConfiguration.class,
            com.lavyoung.ai.linkssh.interfaces.internal.rest.support.ProblemHttpConfiguration.class);
        return context;
    }
}
