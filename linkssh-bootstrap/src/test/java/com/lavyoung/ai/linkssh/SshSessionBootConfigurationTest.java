package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialResolverPort;
import com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh.SshSessionConfiguration;
import com.lavyoung.ai.linkssh.host.HostManagement;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * 验证组合根实际 Boot 启动提供 Duration 转换，不启动数据库、密钥链或 Web 服务。
 */
class SshSessionBootConfigurationTest {

    @Test
    void shouldResolveBundledApplicationPropertiesWithActualBootConversion() {
        try (var context = new SpringApplicationBuilder(SessionOnlyConfiguration.class)
            .web(WebApplicationType.NONE).profiles("desktop-local").registerShutdownHook(false)
            .run("--spring.main.banner-mode=off", "--logging.level.root=WARN")) {
            // 使用真实 application.yml 中的 32 与 5s，避免只验证测试自设的 ISO 格式。
            assertEquals(32, context.getEnvironment().getProperty("linkssh.ssh.max-sessions", Integer.class));
            assertEquals("5s", context.getEnvironment().getProperty("linkssh.ssh.timeouts.close"));
            assertEquals(Duration.ofSeconds(5),
                context.getBeanFactory().getConversionService().convert("5s", Duration.class));
            assertEquals(1, context.getBeansOfType(SshSessionManagement.class).size());
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(SshSessionConfiguration.class)
    static class SessionOnlyConfiguration {
        @Bean
        HostManagement hosts() {
            return mock(HostManagement.class);
        }

        @Bean
        SshCredentialResolverPort resolver() {
            return reference -> Optional.empty();
        }
    }
}
