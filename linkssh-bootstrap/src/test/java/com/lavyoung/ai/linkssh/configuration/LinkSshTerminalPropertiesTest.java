package com.lavyoung.ai.linkssh.configuration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 验证实际 Bootstrap YAML 的终端默认值与 Boot 时长转换。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class LinkSshTerminalPropertiesTest {
    @Test
    void shouldReadTerminalDefaultsAndConvertFiveSecondBudgets() throws Exception {
        StandardEnvironment environment = new StandardEnvironment();
        environment.setConversionService(new ApplicationConversionService());
        for (PropertySource<?> source : new YamlPropertySourceLoader().load(
            "terminal-defaults", new ClassPathResource("application.yml"))) {
            environment.getPropertySources().addFirst(source);
        }
        assertEquals(32, environment.getRequiredProperty("linkssh.ssh.terminal.max-terminals", Integer.class));
        assertEquals(65536, environment.getRequiredProperty("linkssh.ssh.terminal.output-buffer-bytes", Integer.class));
        assertEquals(Duration.ofSeconds(5),
            environment.getRequiredProperty("linkssh.ssh.terminal.timeouts.close", Duration.class));
        assertEquals(Duration.ofSeconds(5),
            environment.getRequiredProperty("linkssh.ssh.timeouts.close", Duration.class));
    }
}
