package com.lavyoung.ai.linkssh.execution.internal.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证正数时长校验、纳秒精确转换及表示范围边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class DurationChecksTest {

    @Test
    void shouldAcceptOneNanosecondAndReturnOriginalObject() {
        Duration duration = Duration.ofNanos(1);
        assertSame(duration, DurationChecks.requirePositive(duration, "Terminal timeout"));
    }

    @Test
    void shouldNotImposeAnUpperBoundOrConvertToNanoseconds() {
        Duration duration = Duration.ofSeconds(Long.MAX_VALUE);
        assertSame(duration, DurationChecks.requirePositive(duration, "Connect timeout"));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void shouldRejectZeroAndNegativeDurations(long nanos) {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> DurationChecks.requirePositive(Duration.ofNanos(nanos), "Probe timeout"));
        assertEquals("Probe timeout must be positive", failure.getMessage());
    }

    @Test
    void shouldRejectMissingDurationWithControlledParameterDescription() {
        NullPointerException failure = assertThrows(NullPointerException.class,
            () -> DurationChecks.requirePositive(null, "SSH close timeout"));
        assertEquals("SSH close timeout must not be null", failure.getMessage());
    }

    @Test
    void shouldRejectMissingParameterDescription() {
        assertThrows(NullPointerException.class,
            () -> DurationChecks.requirePositive(Duration.ofSeconds(1), null));
    }

    @Test
    void shouldConvertPositiveDurationsExactlyIncludingLargestNanosecondValue() {
        assertEquals(1L, DurationChecks.positiveNanos(Duration.ofNanos(1), "Write timeout"));
        assertEquals(1_000_000_007L,
            DurationChecks.positiveNanos(Duration.ofSeconds(1, 7), "Write timeout"));
        assertEquals(Long.MAX_VALUE,
            DurationChecks.positiveNanos(Duration.ofNanos(Long.MAX_VALUE), "Cleanup timeout"));
    }

    @Test
    void shouldRejectNanosecondOverflowAndRetainArithmeticCause() {
        Duration firstOverflow = Duration.ofNanos(Long.MAX_VALUE).plusNanos(1);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> DurationChecks.positiveNanos(firstOverflow, "Cleanup timeout"));
        assertEquals("Cleanup timeout is too large", failure.getMessage());
        assertInstanceOf(ArithmeticException.class, failure.getCause());
    }

    @Test
    void shouldRejectMissingConversionArgumentsWithCallerDescription() {
        NullPointerException failure = assertThrows(NullPointerException.class,
            () -> DurationChecks.positiveNanos(null, "Close timeout"));
        assertEquals("Close timeout must not be null", failure.getMessage());
        assertThrows(NullPointerException.class,
            () -> DurationChecks.positiveNanos(Duration.ofNanos(1), null));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void shouldRejectNonPositiveConversionBeforeUnitConversion(long nanos) {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> DurationChecks.positiveNanos(Duration.ofNanos(nanos), "Write timeout"));
        assertEquals("Write timeout must be positive", failure.getMessage());
    }
}
