package com.lavyoung.ai.linkssh.execution.internal.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证时长基础校验的最小正值、非法输入和不附加业务上限的边界。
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
}
