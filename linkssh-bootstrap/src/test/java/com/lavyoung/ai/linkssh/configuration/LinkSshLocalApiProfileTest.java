package com.lavyoung.ai.linkssh.configuration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.ConsoleAppender;
import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Iterator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 实际加载本地桌面部署资源，校验 Banner 和 stderr 日志分流。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class LinkSshLocalApiProfileTest {

    @Test
    void shouldDisableBannerAndSelectDedicatedLoggingConfiguration() throws Exception {
        MockEnvironment environment = new MockEnvironment();
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load("desktop-local",
            new ClassPathResource("application-desktop-local.yml"));
        sources.forEach(source -> environment.getPropertySources().addLast(source));
        BindResult<Banner.Mode> mode = Binder.get(environment).bind("spring.main.banner-mode", Bindable.of(Banner.Mode.class));
        assertEquals(Banner.Mode.OFF, mode.orElseThrow(IllegalStateException::new));
        assertEquals("classpath:logback-desktop-local.xml", environment.getProperty("logging.config"));
    }

    @Test
    void shouldUseOnlyStderrForNormalLogbackConsoleOutput() throws Exception {
        LoggerContext context = new LoggerContext();
        try {
            JoranConfigurator configurator = new JoranConfigurator();
            configurator.setContext(context);
            configurator.doConfigure(new ClassPathResource("logback-desktop-local.xml").getURL());
            Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
            Iterator<Appender<ILoggingEvent>> appenders = root.iteratorForAppenders();
            assertTrue(appenders.hasNext());
            ConsoleAppender<?> appender = assertInstanceOf(ConsoleAppender.class, appenders.next());
            assertTrue(appender.isStarted());
            assertEquals("System.err", appender.getTarget());
            assertFalse(appenders.hasNext());
        } finally {
            context.stop();
        }
    }
}
