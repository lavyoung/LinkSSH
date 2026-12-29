package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseAttempt;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseWaiter;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.socket.WebSocketSession;

import java.util.UUID;
import java.util.concurrent.*;

import static com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端流打开、未发布终端补偿、绑定期限、关闭执行权与等待方隔离，状态转换使用可控的纳秒读数。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamTest {
    private final WebSocketSession socket = org.mockito.Mockito.mock(WebSocketSession.class);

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
    void invalidCompensationCannotClaimAnOpeningOrPreventNormalPublication() {
        assertThrows(NullPointerException.class, () -> stream.beginOpenCompensation(null));
        assertStillOpening();
        Opened foreign = openedFor(SshSessionId.newId());
        assertThrows(IllegalArgumentException.class, () -> stream.beginOpenCompensation(foreign));
        assertStillOpening();
        stream.markOpened(opened, 100, 10);
        assertFalse(stream.cleanupOnly());
        assertEquals(WAITING_ATTACH, stream.state());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
    }

    @Test
    void publishedTerminalCannotBeReclassifiedAsAnUnpublishedCandidate() {
        stream.markOpened(opened, 100, 10);
        assertTrue(stream.beginClose(CloseReason.OPEN_COMPENSATION, 101).isEmpty());
        assertThrows(IllegalStateException.class, () -> stream.beginOpenCompensation(opened));
        assertThrows(IllegalStateException.class, () -> stream.beginOpenCompensation(openedFor(parent)));
        assertFalse(stream.cleanupOnly());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertEquals(WAITING_ATTACH, stream.state());
        assertTrue(stream.isAttachExpired(110));
        CloseAttempt normal = startClose(CloseReason.EXPLICIT, 110);
        assertTrue(stream.beginClose(CloseReason.OPEN_COMPENSATION, 111).isEmpty());
        assertTrue(stream.markClosed(normal));
    }

    @Test
    void compensationSkipsBindingAndDuplicateResultsCannotReplaceItsTerminal() throws Exception {
        CloseAttempt owner = stream.beginOpenCompensation(opened);
        assertEquals(CloseReason.OPEN_COMPENSATION, owner.reason());
        assertEquals(CLOSING, stream.state());
        assertTrue(stream.cleanupOnly());
        assertFalse(stream.isAttachExpired(Long.MAX_VALUE));
        Opened replacement = openedFor(parent);
        assertThrows(IllegalStateException.class, () -> stream.beginOpenCompensation(opened));
        assertThrows(IllegalStateException.class, () -> stream.beginOpenCompensation(replacement));
        assertThrows(IllegalStateException.class, () -> stream.markOpened(replacement, 100, 10));
        assertSame(reservation, stream.reservation());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        CloseWaiter shutdown = waiter(CloseReason.SHUTDOWN);
        assertTrue(stream.markClosed(owner));
        assertTrue(owner.succeed());
        shutdown.await(0);
        assertEquals(CLOSED, stream.state());
        assertThrows(IllegalStateException.class, () -> stream.beginOpenCompensation(opened));
        assertTrue(stream.beginClose(CloseReason.SHUTDOWN, 111).isEmpty());
    }

    @ParameterizedTest
    @EnumSource(value = CloseReason.class, mode = EnumSource.Mode.EXCLUDE, names = "SHUTDOWN")
    void onlyShutdownCanJoinOrRetryCompensation(CloseReason disallowed) {
        CloseAttempt owner = stream.beginOpenCompensation(opened);
        assertTrue(stream.beginClose(disallowed, 100).isEmpty());
        IllegalStateException failure = new IllegalStateException("Compensation failed");
        assertTrue(stream.markCleanupFailed(owner, failure));
        assertTrue(stream.beginClose(disallowed, 101).isEmpty());
        assertTrue(owner.fail(failure));
        assertTrue(stream.beginClose(disallowed, 102).isEmpty());
        assertEquals(CLEANUP_FAILED, stream.state());
        assertSame(failure, stream.cleanupFailure().orElseThrow());
        CloseAttempt retry = startClose(CloseReason.SHUTDOWN, 103);
        assertTrue(stream.beginClose(disallowed, 104).isEmpty());
        assertTrue(stream.markClosed(retry));
    }

    @Test
    void shutdownWaitsForCompensationFailurePublicationAndRetriesOnlyTheOriginalCandidate() throws Exception {
        CloseAttempt first = stream.beginOpenCompensation(opened);
        CloseWaiter originalWaiter = waiter(CloseReason.SHUTDOWN);
        IllegalStateException failure = new IllegalStateException("Unconfirmed cleanup");
        assertTrue(stream.markCleanupFailed(first, failure));
        CloseWaiter beforeNotification = waiter(CloseReason.SHUTDOWN);
        assertThrows(TimeoutException.class, () -> beforeNotification.await(0));
        assertTrue(first.fail(failure));

        CloseAttempt retry = startClose(CloseReason.SHUTDOWN, 111);
        assertNotSame(first, retry);
        assertEquals(CloseReason.SHUTDOWN, retry.reason());
        assertFalse(stream.markClosed(first));
        assertFalse(stream.markCleanupFailed(first, new IllegalStateException("Late callback")));
        assertTrue(stream.cleanupOnly());
        assertSame(reservation, stream.reservation());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertSame(failure, stream.cleanupFailure().orElseThrow());
        CloseWaiter retryWaiter = waiter(CloseReason.SHUTDOWN);
        assertTrue(stream.markClosed(retry));
        assertTrue(retry.succeed());
        retryWaiter.await(0);
        assertTrue(stream.cleanupFailure().isEmpty());
        assertSame(failure, assertThrows(ExecutionException.class, () -> originalWaiter.await(0)).getCause());
        assertSame(failure, assertThrows(ExecutionException.class, () -> beforeNotification.await(0)).getCause());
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

    @Test
    void invalidCloseResultsLeaveTheCurrentAttemptUsable() {
        stream.markOpened(opened, 100, 10);
        CloseAttempt owner = startClose(CloseReason.EXPLICIT, 101);
        assertThrows(NullPointerException.class, () -> stream.markClosed(null));
        assertThrows(NullPointerException.class, () -> stream.markCleanupFailed(null, new IllegalStateException()));
        assertThrows(NullPointerException.class, () -> stream.markCleanupFailed(owner, null));
        assertEquals(CLOSING, stream.state());
        assertTrue(stream.cleanupFailure().isEmpty());
        assertTrue(stream.markClosed(owner));
    }

    @Test
    void siblingTerminalCannotSubmitResultsEvenWithTheSameCallerParentAndReason() {
        Reservation sibling = new Reservation(UUID.randomUUID(), reservation.callerSessionId(), parent);
        SshTerminalStream other = new SshTerminalStream(sibling);
        other.markOpened(openedFor(parent), 100, 10);
        CloseAttempt foreign = assertInstanceOf(CloseAttempt.class,
            other.beginClose(CloseReason.EXPLICIT, 101).orElseThrow());
        IllegalStateException failure = new IllegalStateException("Foreign result");

        assertFalse(stream.markClosed(foreign));
        assertFalse(stream.markCleanupFailed(foreign, failure));
        assertStillOpening();
        stream.markOpened(opened, 100, 10);
        assertFalse(stream.markClosed(foreign));
        assertFalse(stream.markCleanupFailed(foreign, failure));
        assertEquals(WAITING_ATTACH, stream.state());

        CloseAttempt owner = startClose(CloseReason.EXPLICIT, 101);
        assertFalse(stream.markClosed(foreign));
        assertFalse(stream.markCleanupFailed(foreign, failure));
        assertEquals(CLOSING, stream.state());
        assertTrue(stream.cleanupFailure().isEmpty());
        assertTrue(stream.markClosed(owner));
        assertTrue(other.markCleanupFailed(foreign, failure));
        assertEquals(CLOSED, stream.state());
        assertEquals(CLEANUP_FAILED, other.state());
    }

    @Test
    void closedStreamRejectsLateResultsAndWaitsForSeparateNotification() throws Exception {
        stream.markOpened(opened, 100, 10);
        CloseAttempt owner = startClose(CloseReason.ATTACH_TIMEOUT, 110);
        CloseWaiter observer = waiter(CloseReason.EXPLICIT);
        assertTrue(stream.markClosed(owner));
        assertFalse(stream.markClosed(owner));
        assertFalse(stream.markCleanupFailed(owner, new IllegalStateException("Late failure")));
        assertEquals(CLOSED, stream.state());
        assertTrue(stream.cleanupFailure().isEmpty());
        for (CloseReason reason : CloseReason.values()) {
            assertTrue(stream.beginClose(reason, 111).isEmpty());
        }
        assertThrows(TimeoutException.class, () -> observer.await(0));
        assertTrue(owner.succeed());
        observer.await(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedCleanupPreservesOriginalEvidenceAndDoesNotSignalEarly(boolean cancelled) {
        stream.markOpened(opened, 100, 10);
        CloseAttempt owner = startClose(CloseReason.SHUTDOWN, 101);
        CloseWaiter observer = waiter(CloseReason.EXPLICIT);
        RuntimeException failure = cancelled ? new CancellationException() : new IllegalStateException();
        Throwable cause = new IllegalStateException("Diagnostic marker");
        Throwable secondary = new IllegalStateException("Secondary failure");
        failure.initCause(cause);
        failure.addSuppressed(secondary);

        assertTrue(stream.markCleanupFailed(owner, failure));
        assertFalse(stream.markClosed(owner));
        assertFalse(stream.markCleanupFailed(owner, new IllegalStateException("Late failure")));
        assertEquals(CLEANUP_FAILED, stream.state());
        assertSame(reservation, stream.reservation());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertSame(failure, stream.cleanupFailure().orElseThrow());
        assertSame(cause, failure.getCause());
        assertArrayEquals(new Throwable[]{secondary}, failure.getSuppressed());
        assertEquals("SshTerminalStream[state=CLEANUP_FAILED]", stream.toString());
        assertTrue(stream.beginClose(CloseReason.ATTACH_TIMEOUT, 111).isEmpty());
        assertThrows(TimeoutException.class, () -> observer.await(0));
        assertTrue(owner.fail(failure));
        assertSame(failure, assertThrows(ExecutionException.class, () -> observer.await(0)).getCause());
    }

    @ParameterizedTest
    @EnumSource(value = CloseReason.class, names = {"EXPLICIT", "SHUTDOWN"})
    void requestBeforeFailureNotificationJoinsTheOldRoundAndLaterRequestCanRetry(CloseReason reason)
        throws Exception {
        stream.markOpened(opened, 100, 10);
        CloseAttempt first = startClose(CloseReason.ATTACH_TIMEOUT, 110);
        CloseWaiter original = waiter(CloseReason.EXPLICIT);
        CancellationException failure = new CancellationException("Cleanup stopped");
        assertTrue(stream.markCleanupFailed(first, failure));

        // 注册表已经提交失败状态，但尚未在锁外发布本轮结果。
        CloseWaiter duringNotification = waiter(reason);
        assertThrows(TimeoutException.class, () -> duringNotification.await(0));
        assertEquals(CLEANUP_FAILED, stream.state());
        assertTrue(first.fail(failure));
        assertTrue(stream.beginClose(CloseReason.ATTACH_TIMEOUT, 110).isEmpty());

        CloseAttempt retry = startClose(reason, 110);
        assertNotSame(first, retry);
        assertEquals(reason, retry.reason());
        assertEquals(CLOSING, stream.state());
        assertSame(failure, stream.cleanupFailure().orElseThrow());
        assertSame(reservation, stream.reservation());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        CloseWaiter current = waiter(CloseReason.EXPLICIT);
        assertFalse(stream.markClosed(first));
        assertFalse(stream.markCleanupFailed(first, new IllegalStateException("Late callback")));
        assertThrows(TimeoutException.class, () -> current.await(0));

        assertTrue(stream.markClosed(retry));
        assertTrue(retry.succeed());
        current.await(0);
        assertEquals(CLOSED, stream.state());
        assertTrue(stream.cleanupFailure().isEmpty());
        assertSame(failure, assertThrows(ExecutionException.class, () -> original.await(0)).getCause());
        assertSame(failure, assertThrows(ExecutionException.class, () -> duringNotification.await(0)).getCause());
    }

    @Test
    void repeatedFailuresKeepTheLatestEvidenceAndEachWaiterObservesItsOwnRound() {
        stream.markOpened(opened, 100, 10);
        CloseAttempt first = startClose(CloseReason.EXPLICIT, 101);
        CloseWaiter firstWaiter = waiter(CloseReason.EXPLICIT);
        IllegalStateException firstFailure = new IllegalStateException("First failure");
        assertTrue(stream.markCleanupFailed(first, firstFailure));
        assertTrue(first.fail(firstFailure));
        CloseAttempt second = startClose(CloseReason.EXPLICIT, 110);
        CloseWaiter secondWaiter = waiter(CloseReason.EXPLICIT);
        IllegalStateException secondFailure = new IllegalStateException("Second failure");
        assertTrue(stream.markCleanupFailed(second, secondFailure));
        assertTrue(second.fail(secondFailure));
        assertTrue(stream.beginClose(CloseReason.ATTACH_TIMEOUT, 111).isEmpty());

        CloseAttempt third = startClose(CloseReason.SHUTDOWN, 112);
        assertNotSame(first, third);
        assertNotSame(second, third);
        assertFalse(stream.markClosed(first));
        assertFalse(stream.markClosed(second));
        assertSame(secondFailure, stream.cleanupFailure().orElseThrow());
        assertTrue(stream.markClosed(third));
        assertTrue(third.succeed());
        assertSame(firstFailure, assertThrows(ExecutionException.class, () -> firstWaiter.await(0)).getCause());
        assertSame(secondFailure, assertThrows(ExecutionException.class, () -> secondWaiter.await(0)).getCause());
        assertTrue(stream.cleanupFailure().isEmpty());
    }

    @Test
    void attachmentArgumentsAndUnpublishedStreamsCannotAcquireBinding() {
        assertTrue(stream.beginAttach(100).isEmpty());
        assertThrows(NullPointerException.class, () -> stream.completeAttach(null, socket, 100));
        assertThrows(NullPointerException.class, () -> stream.abortAttach(null, 100));
        assertThrows(NullPointerException.class,
            () -> new Attachment(null, opened.terminalId(), UUID.randomUUID()));
        assertThrows(NullPointerException.class,
            () -> new Attachment(reservation, null, UUID.randomUUID()));
        assertThrows(NullPointerException.class,
            () -> new Attachment(reservation, opened.terminalId(), null));
        stream.beginOpenCompensation(opened);
        assertTrue(stream.beginAttach(100).isEmpty());
        assertEquals(CLOSING, stream.state());
    }

    @Test
    void originalCandidateActivatesOnceAndCannotReopenAnActiveStream() {
        stream.markOpened(opened, 100, 10);
        Attachment candidate = stream.beginAttach(101).orElseThrow();
        assertSame(reservation, candidate.reservation());
        assertEquals(opened.terminalId(), candidate.terminalId());
        assertNotNull(candidate.connectionId());
        assertEquals("TerminalStreamAttachment[redacted]", candidate.toString());
        assertEquals(ATTACHING, stream.state());
        assertTrue(stream.beginAttach(102).isEmpty());
        assertTrue(stream.beginClose(CloseReason.ATTACH_TIMEOUT, 109).isEmpty());
        assertTrue(stream.completeAttach(candidate, socket, 109));
        assertEquals(ACTIVE, stream.state());
        assertFalse(stream.completeAttach(candidate, socket, 109));
        assertFalse(stream.abortAttach(candidate, 109));
        assertTrue(stream.beginAttach(109).isEmpty());
        assertFalse(stream.isAttachExpired(1000));
        assertTrue(stream.beginClose(CloseReason.ATTACH_TIMEOUT, 1000).isEmpty());
        assertEquals(ACTIVE, stream.state());
    }

    @Test
    void abortedAndEqualCopiedCandidatesCannotChangeTheCurrentGeneration() {
        stream.markOpened(opened, 100, 10);
        Attachment first = stream.beginAttach(101).orElseThrow();
        Attachment copy = new Attachment(first.reservation(), first.terminalId(), first.connectionId());
        assertEquals(first, copy);
        assertFalse(stream.completeAttach(copy, socket, 102));
        assertFalse(stream.abortAttach(copy, 102));
        assertTrue(stream.abortAttach(first, 103));
        assertEquals(WAITING_ATTACH, stream.state());
        Attachment next = stream.beginAttach(104).orElseThrow();
        assertNotSame(first, next);
        assertNotEquals(first.connectionId(), next.connectionId());
        assertFalse(stream.completeAttach(first, socket, 105));
        assertFalse(stream.abortAttach(first, 105));
        assertTrue(stream.completeAttach(next, socket, 106));
    }

    @ParameterizedTest
    @ValueSource(longs = {100, -100, Long.MAX_VALUE - 5})
    void retryCannotExtendTheSharedDeadlineIncludingMonotonicClockWrap(long started) {
        stream.markOpened(opened, started, 10);
        Attachment first = stream.beginAttach(started + 1).orElseThrow();
        assertTrue(stream.abortAttach(first, started + 2));
        Attachment second = stream.beginAttach(started + 3).orElseThrow();
        assertFalse(stream.completeAttach(second, socket, started + 10));
        assertFalse(stream.abortAttach(second, started + 10));
        assertTrue(stream.isAttachExpired(started + 10));
        assertEquals(ATTACHING, stream.state());
        CloseAttempt close = startClose(CloseReason.ATTACH_TIMEOUT, started + 10);
        assertEquals(CLOSING, stream.state());
        assertFalse(stream.completeAttach(second, socket, started + 11));
        assertTrue(stream.markClosed(close));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closingInvalidatesCandidatesAndFailureNeverRestoresBinding(boolean active) {
        stream.markOpened(opened, 100, 10);
        Attachment candidate = stream.beginAttach(101).orElseThrow();
        if (active) {
            assertTrue(stream.completeAttach(candidate, socket, 102));
        }
        CloseAttempt close = startClose(CloseReason.EXPLICIT, 103);
        assertFalse(stream.completeAttach(candidate, socket, 104));
        assertFalse(stream.abortAttach(candidate, 104));
        IllegalStateException failure = new IllegalStateException("Synthetic cleanup failure");
        assertTrue(stream.markCleanupFailed(close, failure));
        assertTrue(close.fail(failure));
        assertTrue(stream.beginAttach(105).isEmpty());
        assertFalse(stream.completeAttach(candidate, socket, 105));
        assertFalse(stream.abortAttach(candidate, 105));
        CloseAttempt retry = startClose(CloseReason.SHUTDOWN, 106);
        assertTrue(stream.markClosed(retry));
        assertTrue(stream.beginAttach(107).isEmpty());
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
        assertFalse(stream.cleanupOnly());
        assertTrue(stream.terminalId().isEmpty());
        assertFalse(stream.isAttachExpired(Long.MAX_VALUE));
    }

    private static Opened openedFor(SshSessionId sessionId) {
        return new Opened(SshTerminalId.newId(), sessionId, new SshTerminalSize(80, 24));
    }
}
