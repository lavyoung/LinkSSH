package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 验证实际流配置的绑定、启动校验、纳秒边界和 HTTP 等待预算隔离。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamPropertiesTest {

    private static final String PREFIX = "linkssh.ssh.terminal.stream.";
    private final SshTerminalManagement terminals = mock(SshTerminalManagement.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withInitializer(context -> context.getBeanFactory()
            .setConversionService(ApplicationConversionService.getSharedInstance()))
        .withUserConfiguration(SshTerminalStreamConfiguration.class,
            SshTerminalTaskConfiguration.class, SshTerminalCleanupDiagnostics.class)
        .withBean(SshTerminalManagement.class, () -> terminals)
        .withPropertyValues("spring.profiles.active=desktop-local");

    @Test
    void defaultsAreBoundAndRegisteredThroughTheActualStreamConfiguration() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(SshTerminalStreamProperties.class);
            SshTerminalStreamProperties properties = context.getBean(SshTerminalStreamProperties.class);
            assertEquals(Duration.ofSeconds(10), properties.attachTimeout());
            assertEquals(Duration.ofSeconds(1), properties.checkInterval());
            assertEquals(Duration.ofSeconds(5), properties.shutdownTimeout());
            assertEquals(0, context.getBean(SshTerminalStreamRegistry.class).size());
        });
        verifyNoInteractions(terminals);
    }

    @Test
    void deploymentOverridesBindToTheSameImmutablePropertiesBean() {
        runner.withPropertyValues(PREFIX + "attach-timeout=7s", PREFIX + "check-interval=250ms",
                PREFIX + "shutdown-timeout=2s")
            .run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(SshTerminalStreamProperties.class);
                SshTerminalStreamProperties properties = context.getBean(SshTerminalStreamProperties.class);
                assertEquals(Duration.ofSeconds(7), properties.attachTimeout());
                assertEquals(Duration.ofMillis(250), properties.checkInterval());
                assertEquals(Duration.ofSeconds(2), properties.shutdownTimeout());
            });
        verifyNoInteractions(terminals);
    }

    @ParameterizedTest
    @ValueSource(strings = {"attach-timeout=0s", "attach-timeout=-1ns",
        "check-interval=0s", "check-interval=-1s", "shutdown-timeout=0s", "shutdown-timeout=-1ns"})
    void nonPositiveDurationsFailDuringBootBinding(String setting) {
        runner.withPropertyValues(PREFIX + setting).run(context -> {
            assertThat(context).hasFailed().getFailure().hasRootCauseInstanceOf(BindValidationException.class);
            BindValidationException validation = (BindValidationException)
                org.springframework.core.NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure());
            assertThat(validation.getValidationErrors().getAllErrors())
                .anyMatch(error -> "DurationMin".equals(error.getCode()));
        });
        verifyNoInteractions(terminals);
    }

    @ParameterizedTest
    @ValueSource(strings = {"attach-timeout", "check-interval", "shutdown-timeout"})
    void durationsBeyondLongNanosecondsAreRejectedBeforeRuntimeConversion(String property) {
        String overflow = Duration.ofNanos(Long.MAX_VALUE).plusNanos(1).toString();
        runner.withPropertyValues(PREFIX + property + "=" + overflow).run(context -> {
            assertThat(context).hasFailed().getFailure().hasRootCauseInstanceOf(BindValidationException.class);
            BindValidationException validation = (BindValidationException)
                org.springframework.core.NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure());
            assertThat(validation.getValidationErrors().getAllErrors())
                .anyMatch(error -> "DurationMax".equals(error.getCode()));
        });
        verifyNoInteractions(terminals);
    }

    @Test
    void exactlyOneNanosecondIsValidForAllDurations() {
        runner.withPropertyValues(PREFIX + "attach-timeout=1ns", PREFIX + "check-interval=1ns",
                PREFIX + "shutdown-timeout=1ns")
            .run(context -> {
                assertThat(context).hasNotFailed();
                SshTerminalStreamProperties properties = context.getBean(SshTerminalStreamProperties.class);
                assertEquals(1, properties.attachTimeout().toNanos());
                assertEquals(1, properties.checkInterval().toNanos());
                assertEquals(1, properties.shutdownTimeout().toNanos());
            });
    }

    @Test
    void longMaxNanosecondsIsAcceptedWithoutOverflow() {
        String maximum = Duration.ofNanos(Long.MAX_VALUE).toString();
        runner.withPropertyValues(PREFIX + "attach-timeout=" + maximum,
            PREFIX + "check-interval=" + maximum, PREFIX + "shutdown-timeout=" + maximum).run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalStreamProperties properties = context.getBean(SshTerminalStreamProperties.class);
            assertEquals(Long.MAX_VALUE, properties.attachTimeout().toNanos());
            assertEquals(Long.MAX_VALUE, properties.checkInterval().toNanos());
            assertEquals(Long.MAX_VALUE, properties.shutdownTimeout().toNanos());
        });
    }

    @Test
    void intervalLargerThanAttachBudgetFailsTheRelationshipConstraint() {
        runner.withPropertyValues(PREFIX + "attach-timeout=2s", PREFIX + "check-interval=3s")
            .run(context -> {
                assertThat(context).hasFailed().getFailure().hasRootCauseInstanceOf(BindValidationException.class);
                BindValidationException validation = (BindValidationException)
                    org.springframework.core.NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure());
                assertThat(validation.getValidationErrors().getAllErrors())
                    .anyMatch(error -> "AssertTrue".equals(error.getCode()));
            });
    }

    @ParameterizedTest
    @ValueSource(strings = {"attach-timeout=bad", "check-interval=bad", "shutdown-timeout=bad"})
    void malformedDurationsFailBinding(String setting) {
        runner.withPropertyValues(PREFIX + setting).run(context -> assertThat(context).hasFailed());
        verifyNoInteractions(terminals);
    }

    @Test
    void otherTimeoutNamespacesDoNotChangeTheStreamDefaults() {
        runner.withPropertyValues("linkssh.ssh.timeouts.terminal-open=7s",
            "linkssh.ssh.timeouts.terminal-close=3s",
            "linkssh.ssh.terminal.timeouts.close=17s").run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalStreamProperties properties = context.getBean(SshTerminalStreamProperties.class);
            assertEquals(Duration.ofSeconds(10), properties.attachTimeout());
            assertEquals(Duration.ofSeconds(1), properties.checkInterval());
            assertEquals(Duration.ofSeconds(5), properties.shutdownTimeout());
        });
    }

    @Test
    void inactiveDesktopProfileDoesNotCreateOrValidateStreamProperties() {
        new ApplicationContextRunner()
            .withUserConfiguration(SshTerminalStreamConfiguration.class)
            .withPropertyValues(PREFIX + "attach-timeout=0s", PREFIX + "shutdown-timeout=0s")
            .run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(SshTerminalStreamProperties.class)
                .doesNotHaveBean(SshTerminalStreamRegistry.class)
                .doesNotHaveBean(SshTerminalStreamService.class));
    }

    @Test
    void nullValuesAreReportedOnlyByTheirFieldConstraints() {
        SshTerminalStreamProperties properties = new SshTerminalStreamProperties(null, null, null);
        assertTrue(properties.isCheckIntervalWithinAttachTimeout());
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(properties))
                .hasSize(3)
                .allMatch(violation -> violation.getConstraintDescriptor().getAnnotation()
                    instanceof jakarta.validation.constraints.NotNull);
        }
    }

    @Test
    void shutdownOverrideDoesNotChangeAttachOrCheckDefaults() {
        runner.withPropertyValues(PREFIX + "shutdown-timeout=250ms").run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalStreamProperties properties = context.getBean(SshTerminalStreamProperties.class);
            assertEquals(Duration.ofMillis(250), properties.shutdownTimeout());
            assertEquals(Duration.ofSeconds(10), properties.attachTimeout());
            assertEquals(Duration.ofSeconds(1), properties.checkInterval());
        });
        verifyNoInteractions(terminals);
    }
}
