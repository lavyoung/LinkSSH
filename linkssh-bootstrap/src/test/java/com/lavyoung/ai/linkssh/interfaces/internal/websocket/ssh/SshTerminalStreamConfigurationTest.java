package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenCommand;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 验证终端实际行为与资源边界。
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(15)
class SshTerminalStreamConfigurationTest {
    static ApplicationContextRunner runner(SshTerminalManagement terminals) {
        return new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(SshTerminalStreamConfiguration.class, SshTerminalTaskConfiguration.class,
                SshTerminalProtocolConfiguration.class, SshTerminalCleanupDiagnostics.class)
            .withBean(SshTerminalManagement.class, () -> terminals)
            .withBean(CallerSessionValidity.class, () -> caller -> true)
            .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
            .withPropertyValues("spring.profiles.active=desktop-local", "linkssh.ssh.terminal.max-terminals=2");
    }

    @Test
    void actualAssemblyReusesSingletonsAndStartsOneLifecycle() {
        SshTerminalManagement terminals = mock(SshTerminalManagement.class);
        runner(terminals).run(context -> {
            org.assertj.core.api.Assertions.assertThat(context).hasNotFailed();
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            assertSame(context.getBean(SshTerminalStreamRegistry.class), service.getRegistry());
            assertSame(terminals, service.getTerminals());
            assertSame(context.getBean("sshTerminalIoExecutor"), service.getIoExecutor());
            assertSame(context.getBean("sshTerminalCleanupExecutor"), service.getCleanupExecutor());
            assertTrue(context.getBean(SshTerminalStreamLifecycle.class).isRunning());
            assertEquals(0, service.getRegistry().size());
        });
        verifyNoInteractions(terminals);
    }

    @Test
    void actualLifecycleClosesAnUnattachedTerminalAtTheConfiguredDeadline() {
        SshTerminalManagement terminals = mock(SshTerminalManagement.class);
        runner(terminals).withPropertyValues("linkssh.ssh.terminal.stream.attach-timeout=80ms",
            "linkssh.ssh.terminal.stream.check-interval=10ms").run(context -> {
            UUID caller = UUID.randomUUID();
            SshSessionId parent = SshSessionId.newId();
            SshTerminalId terminal = SshTerminalId.newId();
            when(terminals.open(any())).thenReturn(new Opened(terminal, parent, new SshTerminalSize(80, 24)));
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            assertInstanceOf(Opened.class, service.open(new OpenCommand(caller, parent,
                new SshTerminalSize(80, 24), Duration.ofSeconds(1))));
            await().atMost(Duration.ofSeconds(2)).until(() -> service.getRegistry().size() == 0);
            verify(terminals).close(eq(caller), eq(terminal), any());
        });
    }

    @Test
    void contextCloseCleansUpWhileTheDedicatedExecutorIsStillAvailable() throws Exception {
        SshTerminalManagement terminals = mock(SshTerminalManagement.class);
        AtomicReference<SshTerminalStreamRegistry> registry = new AtomicReference<>();
        runner(terminals).run(context -> {
            UUID caller = UUID.randomUUID();
            SshSessionId parent = SshSessionId.newId();
            SshTerminalId terminal = SshTerminalId.newId();
            when(terminals.open(any())).thenReturn(new Opened(terminal, parent, new SshTerminalSize(80, 24)));
            doAnswer(call -> {
                assertTrue(Thread.currentThread().isVirtual());
                return null;
            })
                .when(terminals).close(any(), any(), any());
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            service.open(new OpenCommand(caller, parent, new SshTerminalSize(80, 24), Duration.ofSeconds(1)));
            registry.set(service.getRegistry());
        });
        assertTrue(registry.get().isStopping());
        assertEquals(0, registry.get().size());
        verify(terminals).close(any(), any(), any());
    }

    @Test
    void capacityOverridesAreAppliedToTheSameRegistry() {
        SshTerminalManagement terminals = mock(SshTerminalManagement.class);
        runner(terminals).withPropertyValues("linkssh.ssh.terminal.max-terminals=1").run(context -> {
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            SshTerminalStreamRegistry registry = service.getRegistry();
            assertTrue(registry.add(new SshTerminalStream(service,
                new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId()))));
            assertFalse(registry.add(new SshTerminalStream(service,
                new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId()))));
            registry.remove(registry.snapshot().getFirst());
        });
    }

    @Test
    void invalidCapacityAndMissingDependenciesFailAssembly() {
        runner(mock(SshTerminalManagement.class)).withPropertyValues("linkssh.ssh.terminal.max-terminals=0")
            .run(context -> org.assertj.core.api.Assertions.assertThat(context).hasFailed());
        new ApplicationContextRunner().withUserConfiguration(SshTerminalStreamConfiguration.class)
            .withPropertyValues("spring.profiles.active=desktop-local", "linkssh.ssh.terminal.max-terminals=1")
            .run(context -> org.assertj.core.api.Assertions.assertThat(context).hasFailed());
    }

    @Test
    void anotherProfileDoesNotCreateLocalRuntimeResources() {
        new ApplicationContextRunner().withUserConfiguration(SshTerminalStreamConfiguration.class,
                SshTerminalTaskConfiguration.class, SshTerminalWebSocketConfiguration.class)
            .run(context -> org.assertj.core.api.Assertions.assertThat(context).hasNotFailed()
                .doesNotHaveBean(SshTerminalStreamService.class).doesNotHaveBean(SshTerminalStreamRegistry.class));
    }
}
