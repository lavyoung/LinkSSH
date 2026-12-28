package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.interfaces.internal.diagnostics.SanitizedTrace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证原始 message 不进入日志、单次记录以及有界 UTF-8 诊断。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class DiagnosticRecorderTest {
    @Test
    void shouldRecordOneBoundedSanitizedEventWithCorrelation() {
        Logger logger = (Logger) LoggerFactory.getLogger(DiagnosticRecorder.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            IllegalArgumentException cause = new IllegalArgumentException("SYNTHETIC_PRIVATE_MARKER");
            IllegalStateException raw = new IllegalStateException("SYNTHETIC_PASSWORD_MARKER", cause);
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

    @ParameterizedTest
    @EnumSource(SshHostKeyManagement.ProbeFailure.class)
    void probeLevelsAndCorrelationUseTheSharedFormatter(SshHostKeyManagement.ProbeFailure reason) {
        withCapturedEvents(appender -> {
            IllegalStateException cause = new IllegalStateException("SYNTHETIC_PRIVATE_MARKER");
            SshHostKeyManagement.ProbeException raw = new SshHostKeyManagement.ProbeException(reason, cause);
            String id = new DiagnosticRecorder().recordAndGenerateErrorId(raw, "ssh.host-key.probe");
            assertNotNull(UUID.fromString(id));
            assertEquals(1, appender.list.size());
            ILoggingEvent event = appender.list.getFirst();
            assertEquals(reason == SshHostKeyManagement.ProbeFailure.UNEXPECTED ? Level.ERROR : Level.WARN,
                event.getLevel());
            assertNull(event.getThrowableProxy());
            String message = event.getFormattedMessage();
            assertTrue(message.startsWith("HTTP dependency failed; operation=ssh.host-key.probe; errorId=" + id));
            assertEquals(SanitizedTrace.format(raw), message.split("sanitizedTrace=", 2)[1]);
            assertFalse(message.contains("SYNTHETIC_"));
            assertSame(cause, raw.getCause());
        });
    }

    @Test
    void nullArgumentsFailWithoutWritingAnEvent() {
        withCapturedEvents(appender -> {
            DiagnosticRecorder recorder = new DiagnosticRecorder();
            assertThrows(NullPointerException.class,
                () -> recorder.recordAndGenerateErrorId(null, "ssh.host-key.probe"));
            assertThrows(NullPointerException.class,
                () -> recorder.recordAndGenerateErrorId(new IllegalStateException(), null));
            assertTrue(appender.list.isEmpty());
        });
    }

    private static void withCapturedEvents(Consumer<ListAppender<ILoggingEvent>> assertions) {
        Logger logger = (Logger) LoggerFactory.getLogger(DiagnosticRecorder.class);
        Level previousLevel = logger.getLevel();
        boolean previousAdditivity = logger.isAdditive();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.TRACE);
        logger.setAdditive(false);
        try {
            assertions.accept(appender);
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previousLevel);
            logger.setAdditive(previousAdditivity);
            appender.stop();
        }
    }
}
