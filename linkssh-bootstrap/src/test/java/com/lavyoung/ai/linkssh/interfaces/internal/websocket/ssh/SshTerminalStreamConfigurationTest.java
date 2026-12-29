package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenCommand;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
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
    private final WebSocketSession socket = mock(WebSocketSession.class);

    private final SshTerminalManagement terminals = mock(SshTerminalManagement.class);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withInitializer(context -> context.getBeanFactory()
            .setConversionService(ApplicationConversionService.getSharedInstance()))
        .withUserConfiguration(SshTerminalStreamConfiguration.class,
            SshTerminalTaskConfiguration.class, SshTerminalCleanupDiagnostics.class)
        .withPropertyValues("spring.profiles.active=desktop-local");

    @BeforeEach
    void makeTheCandidateSocketOpen() {
        when(socket.isOpen()).thenReturn(true);
    }

    @Test
    void defaultCapacityComesFromApplicationYamlAndAllStreamBeansAreSingletons() {
        runner.withBean(SshTerminalManagement.class, () -> terminals).run(context -> {
            assertThat(context).hasNotFailed()
                .hasSingleBean(SshTerminalStreamRegistry.class)
                .hasSingleBean(SshTerminalStreamService.class)
                .hasSingleBean(SshTerminalStreamLifecycle.class);
            assertEquals("32", context.getEnvironment().getProperty("linkssh.ssh.terminal.max-terminals"));
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            assertSame(registry, context.getBean("sshTerminalStreamRegistry"));
            assertSame(service, context.getBean("sshTerminalStreamService"));
            assertSame(context.getBean(SshTerminalStreamLifecycle.class), context.getBean("sshTerminalStreamLifecycle"));
            assertEquals("5s", context.getEnvironment().getProperty("linkssh.ssh.terminal.timeouts.close"));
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
                Attachment first = service.beginAttach(caller, opened.terminalId(), sessions).orElseThrow();
                assertTrue(service.abortAttach(first));
                Attachment current = service.beginAttach(caller, opened.terminalId(), sessions).orElseThrow();
                assertTrue(service.completeAttach(current, socket, sessions));
                assertFalse(service.completeAttach(first, socket, sessions));
                assertFalse(service.abortAttach(first));
                doAnswer(call -> {
                    assertFalse(Thread.holdsLock(registry));
                    service.connectionClosed(current, socket);
                    return null;
                }).when(socket).close(any(org.springframework.web.socket.CloseStatus.class));
                service.close(caller, opened.terminalId(), budget);
                assertEquals(0, registry.size());
                assertThat(registry.findOwned(caller, opened.terminalId())).isEmpty();
                verify(terminals).open(any(OpenCommand.class));
                verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
                verify(sessions, times(6)).isActive(caller);
                verifyNoMoreInteractions(sessions);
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
                .doesNotHaveBean(SshTerminalStreamService.class)
                .doesNotHaveBean(SshTerminalStreamLifecycle.class));
    }

    @Test
    void startingAndClosingTheContainerDoesNotOpenSshOrOperateOnUnregisteredTerminals() {
        runner.withBean(SshTerminalManagement.class, () -> terminals)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertEquals(0, context.getBean(SshTerminalStreamRegistry.class).size());
                context.getBean(SshTerminalStreamService.class);
                context.getBean(SshTerminalStreamLifecycle.class);
                assertEquals(0, context.getBean(SshTerminalCleanupCoordinator.class).size());
                assertEquals(0, context.getBean(SshTerminalCleanupCoordinator.class).size());
                assertTrue(context.getBean(ThreadPoolTaskScheduler.class)
                    .getScheduledThreadPoolExecutor().getQueue().isEmpty());
                verifyNoInteractions(terminals);
            });
        verifyNoInteractions(terminals);
    }

    @ParameterizedTest
    @ValueSource(strings = {"5s", "250ms"})
    void sharedCheckUsesTheConfiguredBudgetAndTheContainerRegistrations(String configuredBudget) {
        runner.withBean(SshTerminalManagement.class, () -> terminals)
            .withPropertyValues("linkssh.ssh.terminal.max-terminals=1",
                "linkssh.ssh.terminal.timeouts.close=" + configuredBudget)
            .run(context -> {
                assertThat(context).hasNotFailed();
                Duration budget = ApplicationConversionService.getSharedInstance().convert(configuredBudget, Duration.class);
                assertNotNull(budget);
                SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
                SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
                SshTerminalStreamLifecycle check = context.getBean(SshTerminalStreamLifecycle.class);
                SshTerminalCleanupCoordinator results = context.getBean(SshTerminalCleanupCoordinator.class);
                SshTerminalCleanupCoordinator tasks = context.getBean(SshTerminalCleanupCoordinator.class);
                UUID caller = UUID.randomUUID();
                SshSessionId parent = SshSessionId.newId();
                Opened opened = new Opened(SshTerminalId.newId(), parent, new SshTerminalSize(80, 24));
                CallerSessionValidity sessions = mock(CallerSessionValidity.class);
                when(sessions.isActive(caller)).thenReturn(true);
                when(terminals.open(any(OpenCommand.class))).thenReturn(opened);
                assertSame(opened, service.open(new OpenCommand(caller, parent, opened.size(), Duration.ofSeconds(5)),
                    new SshTerminalStreamService.OpenPolicy(sessions, Duration.ofNanos(1), budget)));
                await().atMost(3, TimeUnit.SECONDS).until(() -> !registry.findAttachTimeoutCandidates().isEmpty());
                Reservation reservation = registry.findOwned(caller, opened.terminalId()).orElseThrow();
                CountDownLatch entered = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                Thread checking = Thread.currentThread();
                doAnswer(invocation -> {
                    assertNotSame(checking, Thread.currentThread());
                    assertTrue(Thread.currentThread().isVirtual());
                    assertFalse(Thread.holdsLock(registry));
                    assertFalse(Thread.holdsLock(results));
                    Duration remaining = invocation.getArgument(2);
                    assertTrue(remaining.isPositive() && remaining.compareTo(budget) <= 0);
                    entered.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return null;
                }).when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
                try {
                    check.start();
                    check.check();
                    assertTrue(entered.await(3, TimeUnit.SECONDS));
                    check.check();
                    assertEquals(1, tasks.size());
                    assertEquals(1, results.size());
                    assertFalse(tasks.submit(reservation, SshTerminalStream.CloseReason.SHUTDOWN));
                    assertSame(check, context.getBean("sshTerminalStreamLifecycle"));
                } finally {
                    release.countDown();
                }
                await().atMost(3, TimeUnit.SECONDS).until(() -> {
                    check.check();
                    return results.size() == 0;
                });
                assertEquals(0, registry.size());
                assertEquals(0, tasks.size());
                check.stop();
                assertTrue(check.isShutdownComplete());
                assertTrue(context.getBean(ThreadPoolTaskScheduler.class)
                    .getScheduledThreadPoolExecutor().getQueue().isEmpty());
                verify(terminals).open(any(OpenCommand.class));
                verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
                verifyNoMoreInteractions(terminals);
            });
    }

    @Test
    void missingCleanupComponentsFailAssemblyInsteadOfCreatingPrivateRegistrations() {
        new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
            .withInitializer(context -> context.getBeanFactory()
                .setConversionService(ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(SshTerminalStreamConfiguration.class)
            .withBean(SshTerminalManagement.class, () -> terminals)
            .withPropertyValues("spring.profiles.active=desktop-local")
            .run(context -> assertThat(context).hasFailed().getFailure()
                .hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class));
        verifyNoInteractions(terminals);
    }
}
