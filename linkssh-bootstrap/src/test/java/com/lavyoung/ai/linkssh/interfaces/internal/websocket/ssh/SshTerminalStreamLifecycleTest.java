package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenCommand;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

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
class SshTerminalStreamLifecycleTest {

    @Test
    void periodicCheckReclaimsExpiredUnattachedShells() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport(Duration.ofMillis(60),
            Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(15), Duration.ofSeconds(10))) {
            f.open();
            await().atMost(Duration.ofSeconds(1)).untilAsserted(() -> {
                f.service.check();
                assertEquals(0, f.registry.size());
            });
            verify(f.terminals).close(eq(f.caller), eq(f.terminal), any());
        }
    }

    @Test
    void activeFlowClosesDuringStopBeforeExecutorsAreDestroyed() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler scheduler =
                new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler();
            scheduler.initialize();
            try {
                SshTerminalStreamLifecycle lifecycle = new SshTerminalStreamLifecycle(f.service, scheduler);
                assertTrue(lifecycle.isAutoStartup());
                lifecycle.start();
                lifecycle.start();
                assertTrue(lifecycle.isRunning());
                AtomicBoolean callback = new AtomicBoolean();
                lifecycle.stop(() -> callback.set(true));
                assertTrue(callback.get());
                assertFalse(lifecycle.isRunning());
                assertTrue(f.registry.isStopping());
                assertEquals(0, f.registry.size());
                lifecycle.stop();
                verify(f.terminals, times(1)).close(any(), any(), any());
                assertThrows(IllegalStateException.class, lifecycle::start);
            } finally {
                scheduler.destroy();
            }
        }
    }

    @Test
    void interruptedStopSealsAdmissionAndLeavesCleanupRunning() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                release.await(2, TimeUnit.SECONDS);
                return null;
            })
                .when(f.terminals).close(any(), any(), any());
            try {
                Thread.currentThread().interrupt();
                f.service.stopping();
                f.service.stop();
                assertTrue(Thread.currentThread().isInterrupted());
                assertTrue(f.registry.isStopping());
                assertEquals(1, f.registry.size());
            } finally {
                Thread.interrupted();
                release.countDown();
            }
            await().atMost(Duration.ofSeconds(1)).until(() -> f.registry.size() == 0);
        }
    }

    @Test
    void shutdownSubmitsIndependentFlowsInParallel() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport();
             ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor()) {
            f.open();
            SshTerminalId secondId = SshTerminalId.newId();
            doAnswer(call -> {
                OpenCommand command = call.getArgument(0);
                return new Opened(secondId, command.sessionId(), command.size());
            }).when(f.terminals).open(any());
            f.service.open(new OpenCommand(f.caller, SshSessionId.newId(), f.command().size(), Duration.ofSeconds(1)));
            CountDownLatch entered = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                entered.countDown();
                release.await(2, TimeUnit.SECONDS);
                return null;
            })
                .when(f.terminals).close(any(), any(), any());
            try {
                Future<?> stopping = requests.submit(f.service::stop);
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                assertEquals(2, f.registry.size());
                release.countDown();
                stopping.get(2, TimeUnit.SECONDS);
                assertEquals(0, f.registry.size());
            } finally {
                release.countDown();
            }
        }
    }
}
