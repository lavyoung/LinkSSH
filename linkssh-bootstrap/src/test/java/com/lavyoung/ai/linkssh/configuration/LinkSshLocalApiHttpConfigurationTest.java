package com.lavyoung.ai.linkssh.configuration;

import com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.Ordered;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.mock.env.MockPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicBoolean;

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

    private static AnnotationConfigApplicationContext context(String origins) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("local-windows");
        // 补齐 Boot 的严格占位符解析和逗号集合转换，避免轻量容器偏离真实装配。
        context.registerBean(PropertySourcesPlaceholderConfigurer.class, PropertySourcesPlaceholderConfigurer::new);
        context.getBeanFactory().setConversionService(new DefaultConversionService());
        if (origins != null) {
            context.getEnvironment().getPropertySources().addFirst(new MockPropertySource()
                    .withProperty("linkssh.local-api.allowed-origins", origins));
        }
        context.registerBean(LinkSshLocalApiSession.class, () -> mock(LinkSshLocalApiSession.class));
        context.register(LinkSshLocalApiHttpConfiguration.class);
        return context;
    }
}
