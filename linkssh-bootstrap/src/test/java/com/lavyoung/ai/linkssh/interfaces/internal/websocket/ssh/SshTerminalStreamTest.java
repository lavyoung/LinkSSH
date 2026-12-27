package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseAttempt;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseWaiter;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;
import java.util.concurrent.*;

import static com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端流打开、绑定期限、关闭执行权与等待方隔离，状态转换使用可控的纳秒读数。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamTest {

    private final SshSessionId parent = SshSessionId.newId();
    private final Reservation reservation = new Reservation(UUID.randomUUID(), UUID.randomUUID(), parent);
    private final SshTerminalStream stream = new SshTerminalStream(reservation);
    private final Opened opened = openedFor(parent);

    @Test
    void missingReservationOrResultCannotStartWaiting() {
        assertThrows(NullPointerException.class, () -> new SshTerminalStream(null));
        assertThrows(NullPointerException.class, () -> stream.markOpened(null, 100, 10));
        assertStillOpening();
    }

    @Test
    void differentParentCannotClaimTheReservation() {
        Opened foreign = openedFor(SshSessionId.newId());
        assertThrows(IllegalArgumentException.class, () -> stream.markOpened(foreign, 100, 10));
        assertStillOpening();
        stream.markOpened(opened, 200, 10);
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertFalse(stream.isAttachExpired(209));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void nonPositiveBudgetCannotPublishTerminal(long timeoutNanos) {
        assertThrows(IllegalArgumentException.class, () -> stream.markOpened(opened, 100, timeoutNanos));
        assertStillOpening();
    }

    @ParameterizedTest
    @ValueSource(longs = {100, -5, Long.MAX_VALUE - 4})
    void expiresAtDeadlineWithoutChangingStateOrLosingTerminal(long start) {
        // 最后一组读数跨过 long 上界，仍按实际经过的纳秒数判断。
        stream.markOpened(opened, start, 10);
        assertFalse(stream.isAttachExpired(start));
        assertFalse(stream.isAttachExpired(start + 9));
        assertTrue(stream.isAttachExpired(start + 10));
        assertTrue(stream.isAttachExpired(start + 11));
        assertSame(reservation, stream.reservation());
        assertEquals(WAITING_ATTACH, stream.state());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertEquals("SshTerminalStream[state=WAITING_ATTACH]", stream.toString());
    }

    @Test
    void repeatedOpeningCannotReplaceTerminalOrExtendDeadline() {
        stream.markOpened(opened, 100, 10);
        Opened another = openedFor(parent);
        assertThrows(IllegalStateException.class, () -> stream.markOpened(opened, 105, 100));
        assertThrows(IllegalStateException.class, () -> stream.markOpened(another, 109, 100));
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertTrue(stream.isAttachExpired(110));
        assertEquals(WAITING_ATTACH, stream.state());
    }

    @Test
    void openingCannotBeClosedBeforeTheTerminalResultArrives() {
        for (CloseReason reason : CloseReason.values()) {
            assertTrue(stream.beginClose(reason, 100).isEmpty());
        }
        assertStillOpening();
        stream.markOpened(opened, 100, 10);
        assertThrows(NullPointerException.class, () -> stream.beginClose(null, 110));
        assertEquals(WAITING_ATTACH, stream.state());
    }

    @Test
    void timeoutCanStartClosingOnlyWhenTheDeadlineIsReached() {
        stream.markOpened(opened, 100, 10);
        assertTrue(stream.beginClose(CloseReason.ATTACH_TIMEOUT, 109).isEmpty());
        assertEquals(WAITING_ATTACH, stream.state());
        CloseAttempt attempt = startClose(CloseReason.ATTACH_TIMEOUT, 110);
        assertEquals(CloseReason.ATTACH_TIMEOUT, attempt.reason());
        assertEquals(CLOSING, stream.state());
        assertFalse(stream.isAttachExpired(111));
        assertSame(reservation, stream.reservation());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
    }

    @ParameterizedTest
    @EnumSource(value = CloseReason.class, names = {"EXPLICIT", "SHUTDOWN"})
    void firstReasonWinsAndOnlyTheFirstRequestGetsExecutionRights(CloseReason first) throws Exception {
        stream.markOpened(opened, 100, 10);
        CloseAttempt owner = startClose(first, 101);
        CloseWaiter explicit = waiter(CloseReason.EXPLICIT);
        CloseWaiter stopping = waiter(CloseReason.SHUTDOWN);
        CloseWaiter expired = waiter(CloseReason.ATTACH_TIMEOUT);
        assertEquals(first, owner.reason());
        assertTrue(owner.succeed());
        assertFalse(owner.succeed());
        assertFalse(owner.fail(new IllegalStateException("Late failure")));
        explicit.await(0);
        stopping.await(-1);
        expired.await(0);
    }

    @Test
    void timeoutAndInterruptionDoNotCancelTheOtherWaiter() throws Exception {
        stream.markOpened(opened, 100, 10);
        CloseAttempt owner = startClose(CloseReason.EXPLICIT, 101);
        CloseWaiter impatient = waiter(CloseReason.EXPLICIT);
        CloseWaiter other = waiter(CloseReason.SHUTDOWN);
        CountDownLatch entering = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Void> result = executor.submit(() -> {
                entering.countDown();
                other.await(TimeUnit.SECONDS.toNanos(5));
                return null;
            });
            try {
                assertTrue(entering.await(3, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> impatient.await(0));
                try {
                    Thread.currentThread().interrupt();
                    assertThrows(InterruptedException.class, () -> impatient.await(TimeUnit.SECONDS.toNanos(1)));
                } finally {
                    Thread.interrupted();
                }
                assertEquals(CLOSING, stream.state());
                assertFalse(result.isDone());
                assertTrue(owner.succeed());
                result.get(3, TimeUnit.SECONDS);
                impatient.await(0);
            } finally {
                result.cancel(true);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void allWaitersReceiveTheOriginalCleanupFailure(boolean cancelled) {
        stream.markOpened(opened, 100, 10);
        CloseAttempt owner = startClose(CloseReason.SHUTDOWN, 101);
        CloseWaiter first = waiter(CloseReason.EXPLICIT);
        CloseWaiter second = waiter(CloseReason.SHUTDOWN);
        RuntimeException failure = cancelled ? new CancellationException() : new IllegalStateException();
        failure.addSuppressed(new IllegalStateException("Secondary cleanup failure"));
        assertThrows(NullPointerException.class, () -> owner.fail(null));
        assertTrue(owner.fail(failure));
        assertFalse(owner.succeed());
        assertFalse(owner.fail(new IllegalStateException()));
        assertSame(failure, assertThrows(ExecutionException.class, () -> first.await(0)).getCause());
        assertSame(failure, assertThrows(ExecutionException.class, () -> second.await(0)).getCause());
        assertEquals(1, failure.getSuppressed().length);
    }

    private CloseAttempt startClose(CloseReason reason, long nowNanos) {
        return assertInstanceOf(CloseAttempt.class, stream.beginClose(reason, nowNanos).orElseThrow());
    }

    private CloseWaiter waiter(CloseReason reason) {
        return assertInstanceOf(CloseWaiter.class, stream.beginClose(reason, 110).orElseThrow());
    }

    private void assertStillOpening() {
        assertSame(reservation, stream.reservation());
        assertEquals(OPENING, stream.state());
        assertTrue(stream.terminalId().isEmpty());
        assertFalse(stream.isAttachExpired(Long.MAX_VALUE));
    }

    private static Opened openedFor(SshSessionId sessionId) {
        return new Opened(SshTerminalId.newId(), sessionId, new SshTerminalSize(80, 24));
    }
}
