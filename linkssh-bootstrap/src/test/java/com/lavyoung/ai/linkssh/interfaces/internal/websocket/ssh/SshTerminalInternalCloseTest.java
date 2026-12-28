package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.CloseHandle;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Publication;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Rejection;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 验证内部关闭复用显式关闭的预算、执行权、失败保留与中断传播。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalInternalCloseTest {

    private static final Duration BUDGET = Duration.ofSeconds(5);
    private final UUID caller = UUID.randomUUID();
    private final SshSessionId parent = SshSessionId.newId();
    private final Opened opened = new Opened(SshTerminalId.newId(), parent, new SshTerminalSize(80, 24));
    private final SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
    private final SshTerminalManagement terminals = mock(SshTerminalManagement.class);
    private final SshTerminalStreamService service = new SshTerminalStreamService(registry, terminals);

    @Test
    void invalidArgumentsDoNotClaimOwnershipOrCallExecution() {
        Reservation entry = publish(1);
        assertThrows(NullPointerException.class, () -> service.close((Reservation) null, CloseReason.ATTACH_TIMEOUT, BUDGET));
        assertThrows(NullPointerException.class, () -> service.close(entry, (CloseReason) null, BUDGET));
        assertThrows(NullPointerException.class, () -> service.close(entry, CloseReason.ATTACH_TIMEOUT, null));
        assertThrows(IllegalArgumentException.class, () -> service.close(entry, CloseReason.ATTACH_TIMEOUT, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> service.close(entry, CloseReason.ATTACH_TIMEOUT, Duration.ofNanos(-1)));
        assertThrows(ArithmeticException.class, () -> service.close(entry, CloseReason.ATTACH_TIMEOUT, Duration.ofSeconds(Long.MAX_VALUE)));
        verifyNoInteractions(terminals);
        assertSame(entry, registry.findAttachTimeoutCandidates().getFirst());
        assertEquals(1, registry.size());
    }

    @Test
    void unexpiredOrNotYetOpenedStreamsAreIgnored() throws Exception {
        Reservation opening = reserve();
        service.close(opening, CloseReason.ATTACH_TIMEOUT, BUDGET);
        assertEquals(1, registry.size());
        assertEquals(Publication.PUBLISHED, registry.publishOpened(opening, opened, Long.MAX_VALUE));
        service.close(opening, CloseReason.ATTACH_TIMEOUT, BUDGET);
        verifyNoInteractions(terminals);
        assertSame(opening, registry.findOwned(caller, opened.terminalId()).orElseThrow());
    }

    @Test
    void copiedAndStaleReservationsCannotCloseTheCurrentTerminal() throws Exception {
        Reservation original = publish(1);
        Reservation copy = new Reservation(original.operationId(), caller, parent);
        service.close(copy, CloseReason.ATTACH_TIMEOUT, BUDGET);
        verifyNoInteractions(terminals);
        CloseHandle close = registry.beginClose(original, CloseReason.EXPLICIT).orElseThrow();
        assertTrue(registry.completeClose(close));
        Reservation replacement = publish(1);
        service.close(original, CloseReason.ATTACH_TIMEOUT, BUDGET);
        verifyNoInteractions(terminals);
        assertSame(replacement, registry.findOwned(caller, opened.terminalId()).orElseThrow());
    }

    @Test
    void timeoutCloseUsesTrustedIdentityAndRunsOutsideTheRegistryLock() throws Exception {
        Reservation entry = publish(1);
        doAnswer(call -> {
            assertFalse(Thread.holdsLock(registry));
            assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
            assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, parent));
            Duration remaining = call.getArgument(2);
            assertTrue(remaining.isPositive() && remaining.compareTo(BUDGET) <= 0);
            return null;
        }).when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        service.close(entry, CloseReason.ATTACH_TIMEOUT, BUDGET);
        service.close(entry, CloseReason.ATTACH_TIMEOUT, BUDGET);
        verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        verifyNoMoreInteractions(terminals);
        assertEquals(0, registry.size());
        assertTrue(registry.findOwned(caller, opened.terminalId()).isEmpty());
    }

    @Test
    void technicalFailureIsPreservedAndTimeoutCannotRetryCleanupAutomatically() throws Exception {
        Reservation entry = publish(1);
        IllegalStateException raw = new IllegalStateException("Synthetic terminal cleanup failure");
        doThrow(raw).when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        assertSame(raw, assertThrows(IllegalStateException.class,
            () -> service.close(entry, CloseReason.ATTACH_TIMEOUT, BUDGET)));
        service.close(entry, CloseReason.ATTACH_TIMEOUT, BUDGET);
        verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertEquals(1, registry.size());
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
        doNothing().when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        service.close(caller, opened.terminalId(), BUDGET);
        verify(terminals, times(2)).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        assertEquals(0, registry.size());
    }

    @Test
    void interruptedCleanupPreservesTheExceptionAndRestoresTheFlag() throws Exception {
        Reservation entry = publish(1);
        InterruptedException raw = new InterruptedException("Synthetic terminal cleanup interruption");
        doThrow(raw).when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        try {
            assertSame(raw, assertThrows(InterruptedException.class,
                () -> service.close(entry, CloseReason.ATTACH_TIMEOUT, BUDGET)));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(1, registry.size());
        assertSame(entry, registry.findOwned(caller, opened.terminalId()).orElseThrow());
        assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void internalAndExplicitCloseShareOneExecutionAndOneResult(boolean fail) throws Exception {
        Reservation entry = publish(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        IllegalStateException raw = new IllegalStateException("Synthetic terminal cleanup failure");
        doAnswer(call -> {
            entered.countDown();
            assertTrue(finish.await(5, TimeUnit.SECONDS));
            if (fail) {
                throw raw;
            }
            return null;
        }).when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        try (ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Void> owner = tasks.submit(() -> {
                service.close(entry, CloseReason.ATTACH_TIMEOUT, BUDGET);
                return null;
            });
            FutureTask<Void> waiter = new FutureTask<>(() -> {
                service.close(caller, opened.terminalId(), BUDGET);
                return null;
            });
            Thread waiting = null;
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                waiting = Thread.ofPlatform().start(waiter);
                Thread observed = waiting;
                await().atMost(3, TimeUnit.SECONDS).until(() -> observed.getState() == Thread.State.TIMED_WAITING);
                assertEquals(1, registry.size());
                verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
            } finally {
                finish.countDown();
            }
            if (fail) {
                assertSame(raw, assertThrows(ExecutionException.class,
                    () -> owner.get(3, TimeUnit.SECONDS)).getCause());
                ExecutionException observed = assertThrows(ExecutionException.class,
                    () -> waiter.get(3, TimeUnit.SECONDS));
                assertSame(raw, assertInstanceOf(ExecutionException.class, observed.getCause()).getCause());
                assertEquals(1, registry.size());
            } else {
                owner.get(3, TimeUnit.SECONDS);
                waiter.get(3, TimeUnit.SECONDS);
                assertEquals(0, registry.size());
            }
            if (waiting != null) {
                waiting.join(3000);
                assertFalse(waiting.isAlive());
            }
        } finally {
            finish.countDown();
        }
        verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
    }

    @Test
    void internalWaiterTimeoutDoesNotCancelOrDuplicateAnExplicitClose() throws Exception {
        Reservation entry = publish(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertTrue(finish.await(5, TimeUnit.SECONDS));
            return null;
        }).when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        try (ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Void> owner = tasks.submit(() -> {
                service.close(caller, opened.terminalId(), BUDGET);
                return null;
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class,
                    () -> service.close(entry, CloseReason.ATTACH_TIMEOUT, Duration.ofMillis(1)));
                assertEquals(1, registry.size());
                assertFalse(owner.isDone());
                verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
            } finally {
                finish.countDown();
            }
            owner.get(3, TimeUnit.SECONDS);
        } finally {
            finish.countDown();
        }
        assertEquals(0, registry.size());
    }

    @Test
    void hiddenCompensationIsOnlyRetriedByAnActiveShutdown() throws Exception {
        Reservation entry = reserve();
        CloseHandle compensation = registry.beginOpenCompensation(entry, opened).orElseThrow();
        assertTrue(registry.failClose(compensation, new IllegalStateException("Synthetic compensation failure")));
        service.close(entry, CloseReason.ATTACH_TIMEOUT, BUDGET);
        service.close(entry, CloseReason.SHUTDOWN, BUDGET);
        service.close(caller, opened.terminalId(), BUDGET);
        verifyNoInteractions(terminals);
        assertEquals(1, registry.size());
        registry.beginShutdown();
        service.close(entry, CloseReason.SHUTDOWN, BUDGET);
        verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        assertEquals(0, registry.size());
    }

    private Reservation reserve() {
        return assertInstanceOf(Reservation.class, registry.reserve(caller, parent));
    }

    private Reservation publish(long attachNanos) {
        Reservation entry = reserve();
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, attachNanos));
        if (attachNanos == 1) {
            await().atMost(3, TimeUnit.SECONDS).untilAsserted(() ->
                assertTrue(registry.findAttachTimeoutCandidates().contains(entry)));
        }
        return entry;
    }
}
