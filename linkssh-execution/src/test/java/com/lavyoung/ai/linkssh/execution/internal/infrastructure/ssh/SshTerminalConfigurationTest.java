package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.SshTerminalApplicationService;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.core.env.MapPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 验证终端配置的启用范围、参数校验和单例装配，不读取平台凭据。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalConfigurationTest {
    @Test
    void shouldRemainDisabledWithoutMatchingProfile() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(SshTerminalConfiguration.class);
            context.refresh();
            assertTrue(context.getBeansOfType(SshTerminalPort.class).isEmpty());
            assertTrue(context.getBeansOfType(SshTerminalManagement.class).isEmpty());
        }
    }

    @Test
    void shouldCreateOneFacadeAndPortWithoutOpeningConnections() {
        ApacheMinaSshSessionAdapter sessions = mock(ApacheMinaSshSessionAdapter.class);
        SshSessionManagement management = mock(SshSessionManagement.class);
        try (AnnotationConfigApplicationContext context = context("32", "65536", "PT5S")) {
            context.registerBean("sshSessionPort", ApacheMinaSshSessionAdapter.class, () -> sessions);
            context.registerBean(SshSessionManagement.class, () -> management);
            context.refresh();
            assertEquals(1, context.getBeansOfType(SshTerminalPort.class).size());
            assertEquals(1, context.getBeansOfType(SshTerminalManagement.class).size());
            assertInstanceOf(ApacheMinaTerminalAdapter.class, context.getBean(SshTerminalPort.class));
            assertInstanceOf(SshTerminalApplicationService.class, context.getBean(SshTerminalManagement.class));
            assertSame(context.getBean("sshTerminalManagement"), context.getBean(SshTerminalManagement.class));
            assertSame(context.getBean(SshTerminalManagement.class), context.getBean(SshTerminalManagement.class));
            assertTrue(java.util.List.of(context.getBeanFactory().getDependentBeans("sshSessionPort"))
                .contains("sshTerminalPort"));
            assertTrue(java.util.List.of(context.getBeanFactory().getDependentBeans("sshTerminalPort"))
                .contains("sshTerminalManagement"));
            verifyNoInteractions(sessions, management);
        }
    }

    @ParameterizedTest
    @CsvSource({"0,65536,PT5S", "1025,65536,PT5S", "32,0,PT5S", "32,1048577,PT5S",
        "32,65536,PT0S", "32,65536,PT-1S", "32,65536,PT9223372036854775807S"})
    void shouldRejectInvalidConfigurationAtStartup(String capacity, String bytes, String timeout) {
        try (AnnotationConfigApplicationContext context = context(capacity, bytes, timeout)) {
            context.registerBean(ApacheMinaSshSessionAdapter.class, () -> mock(ApacheMinaSshSessionAdapter.class));
            context.registerBean(SshSessionManagement.class, () -> mock(SshSessionManagement.class));
            BeanCreationException failure = assertThrows(BeanCreationException.class, context::refresh);
            assertTrue(failure.contains(IllegalArgumentException.class));
        }
    }

    @Test
    void shouldFailWithoutExistingSessionAdapter() {
        try (AnnotationConfigApplicationContext context = context("32", "65536", "PT5S")) {
            context.registerBean(SshSessionManagement.class, () -> mock(SshSessionManagement.class));
            assertThrows(BeanCreationException.class, context::refresh);
        }
    }

    private static AnnotationConfigApplicationContext context(String capacity, String bytes, String timeout) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("desktop-local");
        DefaultConversionService conversions = new DefaultConversionService();
        conversions.addConverter(String.class, Duration.class, Duration::parse);
        context.getBeanFactory().setConversionService(conversions);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("terminal-test", Map.of(
            "linkssh.ssh.terminal.max-terminals", capacity,
            "linkssh.ssh.terminal.output-buffer-bytes", bytes,
            "linkssh.ssh.terminal.timeouts.close", timeout)));
        context.register(SshTerminalConfiguration.class);
        return context;
    }
}
