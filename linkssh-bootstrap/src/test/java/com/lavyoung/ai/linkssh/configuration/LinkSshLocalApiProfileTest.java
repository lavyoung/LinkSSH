package com.lavyoung.ai.linkssh.configuration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.ConsoleAppender;
import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

/** 实际加载部署资源，避免只编译 Java 而遗漏 Banner 绑定及日志输出目标。 */
class LinkSshLocalApiProfileTest {

    @Test
    void shouldDisableBannerAndSelectDedicatedLoggingConfiguration() throws Exception {
        var environment = new MockEnvironment();
        var sources = new YamlPropertySourceLoader().load("local-windows",
                new ClassPathResource("application-local-windows.yml"));
        sources.forEach(source -> environment.getPropertySources().addLast(source));
        var mode = Binder.get(environment).bind("spring.main.banner-mode", Bindable.of(Banner.Mode.class));
        assertEquals(Banner.Mode.OFF, mode.orElseThrow(IllegalStateException::new));
        assertEquals("classpath:logback-local-windows.xml", environment.getProperty("logging.config"));
    }

    @Test
    void shouldUseOnlyStderrForNormalLogbackConsoleOutput() throws Exception {
        var context = new LoggerContext();
        try {
            var configurator = new JoranConfigurator();
            configurator.setContext(context);
            configurator.doConfigure(new ClassPathResource("logback-local-windows.xml").getURL());
            var root = context.getLogger(Logger.ROOT_LOGGER_NAME);
            var appenders = root.iteratorForAppenders();
            assertTrue(appenders.hasNext());
            var appender = assertInstanceOf(ConsoleAppender.class, appenders.next());
            assertTrue(appender.isStarted());
            assertEquals("System.err", appender.getTarget());
            assertFalse(appenders.hasNext());
        } finally {
            context.stop();
        }
    }
}
