package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 验证打开预留等待的完成条件、超时、释放唤醒与中断传播。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(10)
class SshTerminalRegistryOpeningWaitTest {
    private final UUID caller = UUID.randomUUID();

    @Test
    void shouldRejectWaitingBeforeShutdownStarts() {
        SshTerminalRegistry registry = new SshTerminalRegistry(1);
        assertThrows(IllegalStateException.class, () -> registry.awaitOpenings(0));
    }

    @Test
    void shouldReportCompletionForEmptyRegistryEvenWithExhaustedBudget() throws Exception {
        SshTerminalRegistry registry = new SshTerminalRegistry(1);
        registry.beginShutdown();
        assertTrue(registry.awaitOpenings(0));
        assertTrue(registry.awaitOpenings(-1));
    }

    @Test
    void shouldNotWaitForAlreadyRegisteredActiveChannel() throws Exception {
        SshTerminalRegistry registry = new SshTerminalRegistry(1);
        SshTerminalPort.Channel channel = mock(SshTerminalPort.Channel.class);
        SshTerminalRegistry.Reservation reservation = reserve(registry);
        assertTrue(registry.register(reservation, channel));
        registry.beginShutdown();
        assertTrue(registry.awaitOpenings(0));
        assertSame(channel, registry.find(caller, reservation.terminalId()).orElseThrow().channel());
        verifyNoInteractions(channel);
    }

    @Test
    void shouldReturnFalseOnTimeoutWithoutDroppingUnfinishedReservation() throws Exception {
        SshTerminalRegistry registry = new SshTerminalRegistry(1);
        SshTerminalRegistry.Reservation pending = reserve(registry);
        registry.beginShutdown();
        assertFalse(registry.awaitOpenings(0));
        assertFalse(registry.awaitOpenings(Duration.ofMillis(20).toNanos()));
        assertTrue(registry.release(pending));
    }

    @Test
    void shouldReleaseMonitorAndWaitUntilEveryOpeningIsReleased() throws Exception {
        SshTerminalRegistry registry = new SshTerminalRegistry(2);
        SshTerminalRegistry.Reservation first = reserve(registry);
        SshTerminalRegistry.Reservation second = reserve(registry);
        registry.beginShutdown();
        CountDownLatch entering = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> waiting = executor.submit(() -> {
                entering.countDown();
                return registry.awaitOpenings(Duration.ofSeconds(3).toNanos());
            });
            try {
                assertTrue(entering.await(3, TimeUnit.SECONDS));
                assertTrue(registry.release(first));
                assertFalse(registry.awaitOpenings(0));
                assertFalse(waiting.isDone());
                assertTrue(registry.release(second));
                assertTrue(waiting.get(5, TimeUnit.SECONDS));
            } finally {
                registry.release(first);
                registry.release(second);
                waiting.cancel(true);
            }
        }
    }

    @Test
    void shouldPropagateInterruptionWithoutReleasingPendingReservation() throws Exception {
        SshTerminalRegistry registry = new SshTerminalRegistry(1);
        SshTerminalRegistry.Reservation pending = reserve(registry);
        registry.beginShutdown();
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class,
                () -> registry.awaitOpenings(Duration.ofSeconds(3).toNanos()));
        } finally {
            Thread.interrupted();
        }
        assertTrue(registry.release(pending));
    }

    private SshTerminalRegistry.Reservation reserve(SshTerminalRegistry registry) {
        return assertInstanceOf(SshTerminalRegistry.Reservation.class,
            registry.reserve(caller, SshSessionId.newId()));
    }
}
