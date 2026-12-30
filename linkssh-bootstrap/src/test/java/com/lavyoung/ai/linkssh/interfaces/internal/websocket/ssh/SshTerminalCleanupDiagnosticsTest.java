package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.interfaces.internal.diagnostics.SanitizedTrace;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端清理最终诊断的组件扫描、日志级别、脱敏关联和故障兜底。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalCleanupDiagnosticsTest {

    private final Reservation entry = new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId());
    private final SshTerminalCleanupDiagnostics diagnostics = new SshTerminalCleanupDiagnostics();
    private final Logger logger = (Logger) LoggerFactory.getLogger(SshTerminalCleanupDiagnostics.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previousLevel;
    private boolean previousAdditivity;

    @BeforeEach
    void captureDiagnosticEvents() {
        previousLevel = logger.getLevel();
        previousAdditivity = logger.isAdditive();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.TRACE);
        logger.setAdditive(false);
    }

    @AfterEach
    void restoreLogging() {
        logger.detachAppender(appender);
        logger.setLevel(previousLevel);
        logger.setAdditive(previousAdditivity);
        appender.stop();
    }

    @Test
    void componentScanningFindsOneSingletonWithoutStartingStreamResources() {
        new ApplicationContextRunner().withUserConfiguration(DiagnosticScanConfiguration.class)
            .run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(SshTerminalCleanupDiagnostics.class)
                    .doesNotHaveBean(SshTerminalStreamRegistry.class)
                    .doesNotHaveBean(SshTerminalStreamService.class);
                assertSame(context.getBean(SshTerminalCleanupDiagnostics.class),
                    context.getBean(SshTerminalCleanupDiagnostics.class));
                assertTrue(appender.list.isEmpty());
            });
    }

    @ParameterizedTest
    @MethodSource("failures")
    void oneEventUsesTheRequiredLevelAndSharedSanitization(Throwable raw, Level expectedLevel) {
        IllegalArgumentException cause = new IllegalArgumentException("SYNTHETIC_CAUSE_MARKER");
        IOException suppressed = new IOException("SYNTHETIC_SUPPRESSED_MARKER");
        raw.initCause(cause);
        raw.addSuppressed(suppressed);
        boolean previouslyInterrupted = Thread.currentThread().isInterrupted();
        UUID id = diagnostics.recordAndGenerateErrorId(raw, entry, CloseReason.ATTACH_TIMEOUT);
        assertNotNull(id);
        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.getFirst();
        assertEquals(expectedLevel, event.getLevel());
        assertNull(event.getThrowableProxy());
        String message = event.getFormattedMessage();
        assertTrue(message.startsWith("Terminal cleanup failed; operation=ssh.terminal.cleanup; operationId="
            + entry.operationId() + "; reason=ATTACH_TIMEOUT; errorId=" + id));
        assertEquals(SanitizedTrace.format(raw), message.split("sanitizedTrace=", 2)[1]);
        assertFalse(message.contains("SYNTHETIC_"));
        assertFalse(message.contains(entry.callerSessionId().toString()));
        assertFalse(message.contains(entry.sessionId().value().toString()));
        assertSame(cause, raw.getCause());
        assertSame(suppressed, raw.getSuppressed()[0]);
        assertEquals(previouslyInterrupted, Thread.currentThread().isInterrupted());
    }

    @ParameterizedTest
    @MethodSource("failures")
    void transferFailureUsesTheSameSanitizationWithoutExposingRawThrowableMessages(Throwable raw, Level expectedLevel) {
        IllegalArgumentException cause = new IllegalArgumentException("SYNTHETIC_CAUSE_MARKER");
        raw.initCause(cause);
        UUID id = diagnostics.recordTransferFailure(raw, entry);
        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.getFirst();
        assertEquals(expectedLevel, event.getLevel());
        assertNull(event.getThrowableProxy());
        String message = event.getFormattedMessage();
        assertTrue(message.startsWith("Terminal transfer failed; operation=ssh.terminal.transfer; operationId="
            + entry.operationId() + "; reason=TRANSFER_TERMINATED; errorId=" + id));
        assertTrue(message.contains(SanitizedTrace.format(raw)));
        assertFalse(message.contains("SYNTHETIC_"));
        assertFalse(message.contains(entry.callerSessionId().toString()));
        assertFalse(message.contains(entry.sessionId().value().toString()));
        assertSame(cause, raw.getCause());
    }

    @ParameterizedTest
    @EnumSource(CloseReason.class)
    void trustedCloseReasonsAreRecordedAsControlledNames(CloseReason reason) {
        UUID id = diagnostics.recordAndGenerateErrorId(new IllegalStateException(), entry, reason);
        assertEquals(1, appender.list.size());
        assertTrue(appender.list.getFirst().getFormattedMessage()
            .contains("; reason=" + reason.name() + "; errorId=" + id));
    }

    @Test
    void nullArgumentsFailBeforeAnyEventIsWritten() {
        assertThrows(NullPointerException.class,
            () -> diagnostics.recordAndGenerateErrorId(null, entry, CloseReason.SHUTDOWN));
        assertThrows(NullPointerException.class,
            () -> diagnostics.recordAndGenerateErrorId(new IllegalStateException(), null, CloseReason.SHUTDOWN));
        assertThrows(NullPointerException.class,
            () -> diagnostics.recordAndGenerateErrorId(new IllegalStateException(), entry, null));
        assertTrue(appender.list.isEmpty());
    }

    @Test
    @ResourceLock(Resources.SYSTEM_ERR)
    void formattingFailureUsesOnlySafeCorrelationInConsoleFallback() {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream original = System.err;
        UUID id;
        try (PrintStream redirected = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            System.setErr(redirected);
            id = diagnostics.recordAndGenerateErrorId(new BrokenStack(), entry, CloseReason.SHUTDOWN);
        } finally {
            System.setErr(original);
        }
        String actual = output.toString(StandardCharsets.UTF_8);
        assertEquals("Terminal cleanup diagnostic unavailable; operationId=" + entry.operationId()
            + "; errorId=" + id + System.lineSeparator(), actual);
        assertFalse(actual.contains("SYNTHETIC_"));
        assertTrue(appender.list.isEmpty());
    }

    @Test
    void checkFailureIsSanitizedAndKeepsItsOriginalCause() {
        RuntimeException raw = new RejectedExecutionException("SYNTHETIC_REJECTION_MARKER");
        UUID id = diagnostics.recordCheckFailure(raw, entry, CloseReason.SHUTDOWN);
        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.getFirst();
        assertEquals(Level.WARN, event.getLevel());
        assertNull(event.getThrowableProxy());
        assertTrue(event.getFormattedMessage().contains("operation=ssh.terminal.check"));
        assertTrue(event.getFormattedMessage().contains("errorId=" + id));
        assertFalse(event.getFormattedMessage().contains("SYNTHETIC_"));
        assertFalse(event.getFormattedMessage().contains(entry.callerSessionId().toString()));
    }

    @Test
    void rollbackFailureUpgradesRejectionToErrorWithoutDiscardingTheTree() {
        RuntimeException raw = new RejectedExecutionException("SYNTHETIC_REJECTION_MARKER");
        RuntimeException related = new IllegalStateException("SYNTHETIC_ROLLBACK_MARKER");
        raw.addSuppressed(related);
        diagnostics.recordCheckFailure(raw, entry, CloseReason.SHUTDOWN);
        assertEquals(Level.ERROR, appender.list.getFirst().getLevel());
        assertSame(related, raw.getSuppressed()[0]);
        assertFalse(appender.list.getFirst().getFormattedMessage().contains("SYNTHETIC_"));
    }

    @Test
    void lifecycleFailureAndIncompleteShutdownUseControlledInformation() {
        UUID id = diagnostics.recordLifecycleFailure(new IllegalStateException("SYNTHETIC_GLOBAL_MARKER"));
        diagnostics.shutdownIncomplete(2, 1);
        assertEquals(2, appender.list.size());
        assertEquals(Level.ERROR, appender.list.getFirst().getLevel());
        assertTrue(appender.list.getFirst().getFormattedMessage().contains("errorId=" + id));
        assertFalse(appender.list.getFirst().getFormattedMessage().contains("SYNTHETIC_"));
        assertEquals(Level.WARN, appender.list.getLast().getLevel());
        assertEquals("Terminal stream shutdown incomplete; streams=2; cleanups=1",
            appender.list.getLast().getFormattedMessage());
    }

    @Test
    void nullLifecycleFailureProducesNoEvent() {
        assertThrows(NullPointerException.class, () -> diagnostics.recordLifecycleFailure(null));
        assertThrows(NullPointerException.class, () -> diagnostics.recordCheckFailure(null, entry, CloseReason.SHUTDOWN));
        assertTrue(appender.list.isEmpty());
    }

    private static Stream<Arguments> failures() {
        return Stream.of(
            Arguments.of(new IllegalStateException("SYNTHETIC_SECRET_MARKER"), Level.ERROR),
            Arguments.of(new AssertionError("SYNTHETIC_FATAL_MARKER"), Level.ERROR),
            Arguments.of(new TimeoutException("SYNTHETIC_TIMEOUT_MARKER"), Level.WARN),
            Arguments.of(new InterruptedException("SYNTHETIC_INTERRUPT_MARKER"), Level.WARN));
    }

    /**
     * 仅扫描目标诊断组件，防止装配测试启动无关的流或原生凭据资源。
     */
    @Configuration(proxyBeanMethods = false)
    @ComponentScan(basePackageClasses = SshTerminalCleanupDiagnostics.class, useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = SshTerminalCleanupDiagnostics.class))
    static class DiagnosticScanConfiguration {
    }

    /**
     * 模拟诊断格式化故障，验证其消息不会进入控制台。
     */
    private static final class BrokenStack extends RuntimeException {
        @Override
        public StackTraceElement[] getStackTrace() {
            throw new IllegalStateException("SYNTHETIC_FORMATTING_MARKER");
        }
    }
}
