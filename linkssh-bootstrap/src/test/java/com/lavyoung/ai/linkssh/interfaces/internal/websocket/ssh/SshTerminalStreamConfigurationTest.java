package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenCommand;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 验证终端流的真实 Spring 装配、共享容量、Profile 边界与用例调用链。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamConfigurationTest {

    private final SshTerminalManagement terminals = mock(SshTerminalManagement.class);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(SshTerminalStreamConfiguration.class)
        .withPropertyValues("spring.profiles.active=desktop-local");

    @Test
    void defaultCapacityComesFromApplicationYamlAndBothBeansAreSingletons() {
        runner.withBean(SshTerminalManagement.class, () -> terminals).run(context -> {
            assertThat(context).hasNotFailed()
                .hasSingleBean(SshTerminalStreamRegistry.class)
                .hasSingleBean(SshTerminalStreamService.class);
            assertEquals("32", context.getEnvironment().getProperty("linkssh.ssh.terminal.max-terminals"));
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            assertSame(registry, context.getBean("sshTerminalStreamRegistry"));
            assertSame(service, context.getBean("sshTerminalStreamService"));
            for (int index = 0; index < 32; index++) {
                assertThat(registry.reserve(UUID.randomUUID(), SshSessionId.newId()))
                    .isInstanceOf(SshTerminalStreamRegistry.Reservation.class);
            }
            assertSame(SshTerminalStreamRegistry.Rejection.CAPACITY_EXCEEDED,
                registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
        });
        verifyNoInteractions(terminals);
    }

    @Test
    void serviceUsesTheContainerRegistryAndExecutionForOpenAndClose() throws Exception {
        UUID caller = UUID.randomUUID();
        SshSessionId parent = SshSessionId.newId();
        Opened opened = new Opened(SshTerminalId.newId(), parent, new SshTerminalSize(80, 24));
        CallerSessionValidity sessions = mock(CallerSessionValidity.class);
        when(sessions.isActive(caller)).thenReturn(true);

        runner.withBean(SshTerminalManagement.class, () -> terminals)
            .withPropertyValues("linkssh.ssh.terminal.max-terminals=1")
            .run(context -> {
                assertThat(context).hasNotFailed();
                SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
                SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
                assertEquals(0, registry.size());
                when(terminals.open(any(OpenCommand.class))).thenAnswer(call -> {
                    assertFalse(Thread.holdsLock(registry));
                    assertEquals(1, registry.size());
                    assertSame(SshTerminalStreamRegistry.Rejection.CAPACITY_EXCEEDED,
                        registry.reserve(caller, parent));
                    OpenCommand forwarded = call.getArgument(0);
                    assertEquals(caller, forwarded.callerSessionId());
                    assertEquals(parent, forwarded.sessionId());
                    return opened;
                });
                doAnswer(call -> {
                    assertFalse(Thread.holdsLock(registry));
                    assertEquals(1, registry.size());
                    return null;
                }).when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));

                Duration budget = Duration.ofSeconds(5);
                assertSame(opened, service.open(new OpenCommand(caller, parent, opened.size(), budget),
                    new SshTerminalStreamService.OpenPolicy(sessions, budget, budget)));
                assertThat(registry.findOwned(caller, opened.terminalId())).isPresent();
                service.close(caller, opened.terminalId(), budget);
                assertEquals(0, registry.size());
                assertThat(registry.findOwned(caller, opened.terminalId())).isEmpty();
                verify(terminals).open(any(OpenCommand.class));
                verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
                verifyNoMoreInteractions(terminals);
            });
    }

    @Test
    void overriddenCapacityAppliesToTheSharedRegistry() {
        runner.withBean(SshTerminalManagement.class, () -> terminals)
            .withPropertyValues("linkssh.ssh.terminal.max-terminals=2")
            .run(context -> {
                assertThat(context).hasNotFailed();
                SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
                UUID caller = UUID.randomUUID();
                assertThat(registry.reserve(caller, SshSessionId.newId()))
                    .isInstanceOf(SshTerminalStreamRegistry.Reservation.class);
                assertThat(registry.reserve(caller, SshSessionId.newId()))
                    .isInstanceOf(SshTerminalStreamRegistry.Reservation.class);
                assertSame(SshTerminalStreamRegistry.Rejection.CAPACITY_EXCEEDED,
                    registry.reserve(caller, SshSessionId.newId()));
            });
        verifyNoInteractions(terminals);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void nonPositiveCapacityFailsStartup(int capacity) {
        runner.withBean(SshTerminalManagement.class, () -> terminals)
            .withPropertyValues("linkssh.ssh.terminal.max-terminals=" + capacity)
            .run(context -> assertThat(context).hasFailed()
                .getFailure().hasRootCauseInstanceOf(IllegalArgumentException.class));
        verifyNoInteractions(terminals);
    }

    @Test
    void missingExecutionFailsInsteadOfBuildingAnotherImplementation() {
        runner.run(context -> assertThat(context).hasFailed()
            .getFailure().hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class));
    }

    @Test
    void missingCapacityDoesNotSilentlyChooseAnotherDefault() {
        new ApplicationContextRunner()
            .withUserConfiguration(SshTerminalStreamConfiguration.class)
            .withBean(SshTerminalManagement.class, () -> terminals)
            .withPropertyValues("spring.profiles.active=desktop-local")
            .run(context -> assertThat(context).hasFailed());
        verifyNoInteractions(terminals);
    }

    @Test
    void inactiveDesktopProfileDoesNotRequireExecutionOrCapacity() {
        new ApplicationContextRunner()
            .withUserConfiguration(SshTerminalStreamConfiguration.class)
            .run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(SshTerminalStreamRegistry.class)
                .doesNotHaveBean(SshTerminalStreamService.class));
    }

    @Test
    void startingAndClosingTheContainerDoesNotOpenSshOrOperateOnUnregisteredTerminals() {
        runner.withBean(SshTerminalManagement.class, () -> terminals)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertEquals(0, context.getBean(SshTerminalStreamRegistry.class).size());
                context.getBean(SshTerminalStreamService.class);
                verifyNoInteractions(terminals);
            });
        verifyNoInteractions(terminals);
    }
}
