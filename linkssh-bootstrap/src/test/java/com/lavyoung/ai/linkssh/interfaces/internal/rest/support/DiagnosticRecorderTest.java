package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证原始 message 不进入日志、单次记录以及有界 UTF-8 诊断。
 */
class DiagnosticRecorderTest {
    @Test
    void shouldRecordOneBoundedSanitizedEventWithCorrelation() {
        Logger logger = (Logger) LoggerFactory.getLogger(DiagnosticRecorder.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var cause = new IllegalArgumentException("SYNTHETIC_PRIVATE_MARKER");
            var raw = new IllegalStateException("SYNTHETIC_PASSWORD_MARKER", cause);
            for (int i = 0; i < 8; i++) raw.addSuppressed(new RuntimeException("SYNTHETIC_SUPPRESSED_MARKER"));
            StackTraceElement[] frames = new StackTraceElement[100];
            for (int i = 0; i < frames.length; i++)
                frames[i] = new StackTraceElement(
                    "ExampleClass" + "类".repeat(400), "method", "Example.java", i);
            raw.setStackTrace(frames);
            String id = new DiagnosticRecorder().recordAndGenerateErrorId(raw, "ssh.host-key.probe");
            assertNotNull(UUID.fromString(id));
            assertEquals(1, appender.list.size());
            ILoggingEvent event = appender.list.getFirst();
            assertEquals(Level.ERROR, event.getLevel());
            assertNull(event.getThrowableProxy());
            String message = event.getFormattedMessage();
            assertTrue(message.contains(id));
            assertFalse(message.contains("SYNTHETIC_"));
            String trace = message.substring(message.indexOf("sanitizedTrace=") + "sanitizedTrace=".length());
            assertTrue(trace.getBytes(StandardCharsets.UTF_8).length <= 8192);
            assertTrue(trace.contains("[trace truncated]"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
