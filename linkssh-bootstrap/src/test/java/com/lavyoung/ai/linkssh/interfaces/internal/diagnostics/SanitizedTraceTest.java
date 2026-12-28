package com.lavyoung.ai.linkssh.interfaces.internal.diagnostics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证共用诊断文本的脱敏、关系和字节边界，以及并发调用隔离。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SanitizedTraceTest {

    @Test
    void typesFramesAndRelationshipsRemainWithoutMessagesOrThrowableMutation() {
        IllegalArgumentException cause = empty(new IllegalArgumentException("SYNTHETIC_CAUSE_MARKER"));
        IOException suppressed = empty(new IOException("SYNTHETIC_SUPPRESSED_MARKER"));
        IllegalStateException raw = new IllegalStateException("SYNTHETIC_SECRET_MARKER", cause);
        StackTraceElement frame = new StackTraceElement("app.Component", "execute", "Component.java", 42);
        raw.setStackTrace(new StackTraceElement[]{frame});
        raw.addSuppressed(suppressed);
        String actual = SanitizedTrace.format(raw);
        assertEquals("exception: java.lang.IllegalStateException\n"
            + "  at app.Component.execute(Component.java:42)\n"
            + "cause: java.lang.IllegalArgumentException\n"
            + "suppressed: java.io.IOException\n", actual);
        assertFalse(actual.contains("SYNTHETIC_"));
        assertSame(cause, raw.getCause());
        assertSame(suppressed, raw.getSuppressed()[0]);
        assertEquals(frame, raw.getStackTrace()[0]);
    }

    @Test
    void exceptionMessagesAndThrowableRenderingAreNeverRequested() {
        String actual = SanitizedTrace.format(new MessageTrap());
        assertTrue(actual.contains(MessageTrap.class.getName()));
    }

    @Test
    void nullFailureIsRejected() {
        assertThrows(NullPointerException.class, () -> SanitizedTrace.format(null));
    }

    @ParameterizedTest
    @ValueSource(ints = {20, 21, 100})
    void framesAreLimitedToTwentyPerException(int count) {
        RuntimeException raw = new RuntimeException("SYNTHETIC_SECRET_MARKER");
        StackTraceElement[] frames = new StackTraceElement[count];
        for (int index = 0; index < count; index++) {
            frames[index] = new StackTraceElement("Frame" + index, "execute", "Source.java", index);
        }
        raw.setStackTrace(frames);
        String actual = SanitizedTrace.format(raw);
        assertEquals(20, actual.lines().filter(line -> line.startsWith("  at ")).count());
        assertTrue(actual.contains("Frame19.execute"));
        assertFalse(actual.contains("Frame20.execute"));
        assertEquals(count > 20, actual.contains("[trace truncated]"));
    }

    @Test
    void relationshipDepthIncludesTheRootAndStopsAfterThreeLevels() {
        UnsupportedOperationException fourth = empty(new UnsupportedOperationException("SYNTHETIC_FOURTH"));
        IllegalArgumentException third = empty(new IllegalArgumentException("SYNTHETIC_THIRD", fourth));
        IOException second = empty(new IOException("SYNTHETIC_SECOND", third));
        IllegalStateException root = empty(new IllegalStateException("SYNTHETIC_ROOT", second));
        String actual = SanitizedTrace.format(root);
        assertTrue(actual.contains("IllegalStateException"));
        assertTrue(actual.contains("cause: java.io.IOException"));
        assertTrue(actual.contains("cause: java.lang.IllegalArgumentException"));
        assertFalse(actual.contains("UnsupportedOperationException"));
        assertTrue(actual.contains("[trace truncated]"));
        assertFalse(actual.contains("SYNTHETIC_"));
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void onlyTwoSuppressedExceptionsAreExpanded(int count) {
        RuntimeException raw = empty(new RuntimeException("SYNTHETIC_ROOT"));
        raw.addSuppressed(empty(new ArithmeticException("SYNTHETIC_FIRST")));
        raw.addSuppressed(empty(new NumberFormatException("SYNTHETIC_SECOND")));
        if (count == 3) {
            raw.addSuppressed(empty(new ClassCastException("SYNTHETIC_THIRD")));
        }
        String actual = SanitizedTrace.format(raw);
        assertTrue(actual.contains("suppressed: java.lang.ArithmeticException"));
        assertTrue(actual.contains("suppressed: java.lang.NumberFormatException"));
        assertFalse(actual.contains("ClassCastException"));
        assertEquals(count > 2, actual.contains("[trace truncated]"));
    }

    @Test
    void cyclesAreIdentifiedByObjectIdentity() {
        RuntimeException first = empty(new RuntimeException("SYNTHETIC_FIRST"));
        IllegalStateException second = empty(new IllegalStateException("SYNTHETIC_SECOND"));
        first.initCause(second);
        second.initCause(first);
        String actual = SanitizedTrace.format(first);
        assertTrue(actual.contains("[cycle]"));
        assertFalse(actual.contains("SYNTHETIC_"));
    }

    @Test
    void utf8LimitIncludesTruncationMarkerAndKeepsCompleteCodePoints() {
        RuntimeException raw = new RuntimeException("SYNTHETIC_SECRET_MARKER");
        StackTraceElement[] frames = new StackTraceElement[20];
        for (int index = 0; index < frames.length; index++) {
            frames[index] = new StackTraceElement("Class" + "测🚀".repeat(60), "execute", "Source.java", index);
        }
        raw.setStackTrace(frames);
        String actual = SanitizedTrace.format(raw);
        assertTrue(actual.getBytes(StandardCharsets.UTF_8).length <= 8192);
        assertTrue(actual.endsWith("[trace truncated]"));
        assertEquals(actual, new String(actual.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        assertFalse(actual.contains("SYNTHETIC_"));
    }

    @Test
    void individualFrameTextIsBoundedBeforeBuildingTheWholeTrace() {
        RuntimeException raw = new RuntimeException("SYNTHETIC_SECRET_MARKER");
        raw.setStackTrace(new StackTraceElement[]{
            new StackTraceElement("A".repeat(2000), "execute", "Source.java", 1)});
        String frame = SanitizedTrace.format(raw).lines().filter(line -> line.startsWith("  at "))
            .findFirst().orElseThrow();
        assertEquals(5 + 512, frame.length());
    }

    @Test
    void concurrentCallsKeepTheirOwnFramesAndVisitedObjects() throws Exception {
        List<Future<String>> results = new ArrayList<>();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                RuntimeException raw = new RuntimeException("SYNTHETIC_SECRET_MARKER");
                raw.setStackTrace(new StackTraceElement[]{
                    new StackTraceElement("Task" + index, "execute", "Source.java", index)});
                results.add(workers.submit(() -> SanitizedTrace.format(raw)));
            }
            for (int index = 0; index < results.size(); index++) {
                String actual = results.get(index).get(3, TimeUnit.SECONDS);
                assertEquals("exception: java.lang.RuntimeException\n  at Task" + index
                    + ".execute(Source.java:" + index + ")\n", actual);
            }
        }
    }

    private static <T extends Throwable> T empty(T failure) {
        failure.setStackTrace(new StackTraceElement[0]);
        return failure;
    }

    /**
     * 若格式化路径读取异常消息或直接渲染 Throwable，则立即使测试失败。
     */
    private static final class MessageTrap extends RuntimeException {

        @Override
        public String getMessage() {
            throw new AssertionError("Diagnostic must not read an exception message");
        }

        @Override
        public String getLocalizedMessage() {
            throw new AssertionError("Diagnostic must not read a localized exception message");
        }

        @Override
        public String toString() {
            throw new AssertionError("Diagnostic must not render a Throwable");
        }
    }
}
