package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseAttempt;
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
import static org.mockito.Mockito.*;

/**
 * 验证待绑定终端的显式关闭。保留真实注册表和流状态，仅替换 Execution 公开用例。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamServiceTest {

    private static final Duration BUDGET = Duration.ofSeconds(5);
    private final UUID caller = UUID.randomUUID();
    private final SshSessionId parent = SshSessionId.newId();
    private final SshTerminalId terminal = SshTerminalId.newId();
    private final Opened opened = new Opened(terminal, parent, new SshTerminalSize(80, 24));
    private final SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
    private final SshTerminalManagement terminals = mock(SshTerminalManagement.class);
    private final SshTerminalStreamService service = new SshTerminalStreamService(registry, terminals);

    @Test
    void invalidArgumentsCannotClaimCloseOrChangeAdmission() {
        publish();
        assertThrows(NullPointerException.class, () -> service.close(null, terminal, BUDGET));
        assertThrows(NullPointerException.class, () -> service.close(caller, null, BUDGET));
        assertThrows(NullPointerException.class, () -> service.close(caller, terminal, null));
        assertThrows(IllegalArgumentException.class, () -> service.close(caller, terminal, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> service.close(caller, terminal, Duration.ofNanos(-1)));
        assertThrows(ArithmeticException.class, () -> service.close(caller, terminal, Duration.ofSeconds(Long.MAX_VALUE)));
        verifyNoInteractions(terminals);
        CloseHandle owner = registry.beginClose(caller, terminal).orElseThrow();
        assertInstanceOf(CloseAttempt.class, owner.decision());
        assertTrue(registry.completeClose(owner));
    }

    @Test
    void foreignAndUnknownRequestsLeaveTheOwnedTerminalAlone() throws Exception {
        Reservation original = publish();
        service.close(UUID.randomUUID(), terminal, BUDGET);
        service.close(caller, SshTerminalId.newId(), BUDGET);
        assertSame(original, registry.findOwned(caller, terminal).orElseThrow());
        verifyNoInteractions(terminals);
    }

    @Test
    void explicitCloseCannotJoinOrReleaseHiddenCompensation() throws Exception {
        Reservation entry = assertInstanceOf(Reservation.class, registry.reserve(caller, parent));
        CloseHandle hidden = registry.beginOpenCompensation(entry, opened).orElseThrow();
        service.close(caller, terminal, BUDGET);
        verifyNoInteractions(terminals);
        assertEquals(1, registry.size());
        assertTrue(registry.completeClose(hidden));
    }

    @Test
    void closeRunsOutsideRegistryLockAndReleasesOnlyAfterExecutionReturns() throws Exception {
        Reservation original = publish();
        doAnswer(call -> {
            assertFalse(Thread.holdsLock(registry));
            assertSame(original, registry.findOwned(caller, terminal).orElseThrow());
            assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, parent));
            Duration remaining = call.getArgument(2);
            assertTrue(remaining.isPositive() && remaining.compareTo(BUDGET) <= 0);
            return null;
        }).when(terminals).close(eq(caller), eq(terminal), any(Duration.class));

        service.close(caller, terminal, BUDGET);
        service.close(caller, terminal, BUDGET);
        verify(terminals).close(eq(caller), eq(terminal), any(Duration.class));
        verifyNoMoreInteractions(terminals);
        assertTrue(registry.findOwned(caller, terminal).isEmpty());
        assertEquals(0, registry.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentCallerObservesTheOwnersResultWithoutClosingAgain(boolean fail) throws Exception {
        Reservation entry = publish();
        IllegalStateException cause = new IllegalStateException("Terminal cleanup failed");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertTrue(finish.await(5, TimeUnit.SECONDS));
            if (fail) {
                throw cause;
            }
            return null;
        }).when(terminals).close(eq(caller), eq(terminal), any(Duration.class));

        try (ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Void> owner = tasks.submit(() -> {
                service.close(caller, terminal, BUDGET);
                return null;
            });
            FutureTask<Void> observation = new FutureTask<>(() -> {
                service.close(caller, terminal, BUDGET);
                return null;
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                Thread waiter = Thread.ofPlatform().start(observation);
                // 观察者确实已在共享结果上等待，再让执行方返回。
                awaitState(waiter, Thread.State.TIMED_WAITING);
                assertEquals(1, registry.size());
            } finally {
                finish.countDown();
            }
            if (fail) {
                assertSame(cause, assertThrows(ExecutionException.class, () -> owner.get(3, TimeUnit.SECONDS)).getCause());
                ExecutionException observed = assertThrows(ExecutionException.class,
                    () -> observation.get(3, TimeUnit.SECONDS));
                assertSame(cause, assertInstanceOf(ExecutionException.class, observed.getCause()).getCause());
                assertSame(entry, registry.findOwned(caller, terminal).orElseThrow());
            } else {
                owner.get(3, TimeUnit.SECONDS);
                observation.get(3, TimeUnit.SECONDS);
                assertEquals(0, registry.size());
            }
        }
        verify(terminals).close(eq(caller), eq(terminal), any(Duration.class));
    }

    @Test
    void waiterTimeoutAndInterruptionLeaveOriginalAttemptInCharge() throws Exception {
        publish();
        CloseHandle owner = registry.beginClose(caller, terminal).orElseThrow();
        assertThrows(TimeoutException.class, () -> service.close(caller, terminal, Duration.ofMillis(5)));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> service.close(caller, terminal, BUDGET));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(terminals);
        assertEquals(1, registry.size());
        assertTrue(registry.completeClose(owner));
        assertEquals(0, registry.size());
    }

    @Test
    void interruptedOwnerPreservesTheFlagAndCapacityUntilExplicitRetry() throws Exception {
        Reservation entry = publish();
        InterruptedException failure = new InterruptedException("Interrupted during cleanup");
        doThrow(failure).doNothing().when(terminals).close(eq(caller), eq(terminal), any(Duration.class));
        try {
            assertSame(failure, assertThrows(InterruptedException.class, () -> service.close(caller, terminal, BUDGET)));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertSame(entry, registry.findOwned(caller, terminal).orElseThrow());
        assertSame(Rejection.CAPACITY_EXCEEDED, registry.reserve(caller, parent));
        service.close(caller, terminal, BUDGET);
        verify(terminals, times(2)).close(eq(caller), eq(terminal), any(Duration.class));
        assertEquals(0, registry.size());
    }

    @Test
    void exhaustedOwnerRecordsFailureWithoutStartingExecutionAndCanRetry() throws Exception {
        Reservation entry = publish();
        Duration shortBudget = Duration.ofMillis(1);
        FutureTask<Void> delayed = new FutureTask<>(() -> {
            service.close(caller, terminal, shortBudget);
            return null;
        });
        synchronized (registry) {
            Thread owner = Thread.ofPlatform().start(delayed);
            // 已开始计时且尚未取得注册表锁，确保整个预算消耗在锁竞争期间。
            awaitState(owner, Thread.State.BLOCKED);
            TimeUnit.NANOSECONDS.sleep(shortBudget.toNanos());
        }
        ExecutionException observed = assertThrows(ExecutionException.class, () -> delayed.get(3, TimeUnit.SECONDS));
        assertInstanceOf(TimeoutException.class, observed.getCause());
        assertSame(entry, registry.findOwned(caller, terminal).orElseThrow());
        verifyNoInteractions(terminals);
        service.close(caller, terminal, BUDGET);
        verify(terminals).close(eq(caller), eq(terminal), any(Duration.class));
        assertEquals(0, registry.size());
    }

    private Reservation publish() {
        Reservation entry = assertInstanceOf(Reservation.class, registry.reserve(caller, parent));
        assertEquals(Publication.PUBLISHED, registry.publishOpened(entry, opened, BUDGET.toNanos()));
        return entry;
    }

    private static void awaitState(Thread thread, Thread.State expected) {
        await().pollInSameThread().pollInterval(Duration.ofMillis(5)).atMost(Duration.ofSeconds(3))
            .until(() -> thread.getState() == expected);
    }
}
