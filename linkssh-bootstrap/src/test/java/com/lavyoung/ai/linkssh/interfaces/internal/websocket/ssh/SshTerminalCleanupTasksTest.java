package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupTasks.Admission;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupTasks.Rejection;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupTasks.Ticket;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.CloseHandle;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证清理任务的有界登记、并发去重、执行阶段竞争及原始票据隔离。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalCleanupTasksTest {

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void nonPositiveCapacityIsRejected(int capacity) {
        assertThrows(IllegalArgumentException.class, () -> new SshTerminalCleanupTasks(capacity));
    }

    @Test
    void nullArgumentsDoNotConsumeOrReleaseCapacity() {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        assertThrows(NullPointerException.class, () -> tasks.reserve(null));
        assertThrows(NullPointerException.class, () -> tasks.start(null));
        assertThrows(NullPointerException.class, () -> tasks.rejected(null));
        assertThrows(NullPointerException.class, () -> tasks.finished(null));
        assertEquals(0, tasks.size());
    }

    @Test
    void duplicateOperationIsRejectedBeforeTheCapacityCheckIncludingEqualCopies() {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        Reservation entry = reservation();
        Ticket ticket = assertInstanceOf(Ticket.class, tasks.reserve(entry));
        assertSame(entry, ticket.reservation());
        assertSame(Rejection.ALREADY_REGISTERED, tasks.reserve(entry));
        assertSame(Rejection.ALREADY_REGISTERED,
            tasks.reserve(new Reservation(entry.operationId(), entry.callerSessionId(), entry.sessionId())));
        assertSame(Rejection.CAPACITY_EXCEEDED, tasks.reserve(reservation()));
        assertEquals(1, tasks.size());
        assertTrue(tasks.rejected(ticket));
        assertEquals(0, tasks.size());
    }

    @Test
    void pendingTaskCanOnlyBeReleasedAsRejected() {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        Ticket ticket = assertInstanceOf(Ticket.class, tasks.reserve(reservation()));
        assertFalse(tasks.finished(ticket));
        assertEquals(1, tasks.size());
        assertTrue(tasks.rejected(ticket));
        assertFalse(tasks.start(ticket));
        assertFalse(tasks.finished(ticket));
        assertFalse(tasks.rejected(ticket));
        assertEquals(0, tasks.size());
    }

    @Test
    void runningTaskRetainsRegistrationUntilItsOwnerFinishes() {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        Reservation entry = reservation();
        Ticket ticket = assertInstanceOf(Ticket.class, tasks.reserve(entry));
        assertTrue(tasks.start(ticket));
        assertFalse(tasks.start(ticket));
        assertFalse(tasks.rejected(ticket));
        assertSame(Rejection.ALREADY_REGISTERED, tasks.reserve(entry));
        assertSame(Rejection.CAPACITY_EXCEEDED, tasks.reserve(reservation()));
        assertEquals(1, tasks.size());
        assertTrue(tasks.finished(ticket));
        assertFalse(tasks.finished(ticket));
        assertEquals(0, tasks.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oldCallbacksCannotStartOrReleaseAReplacementForTheSameOperation(boolean oldStarted) {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        Reservation entry = reservation();
        Ticket old = assertInstanceOf(Ticket.class, tasks.reserve(entry));
        if (oldStarted) {
            assertTrue(tasks.start(old));
            assertTrue(tasks.finished(old));
        } else {
            assertTrue(tasks.rejected(old));
        }
        Ticket replacement = assertInstanceOf(Ticket.class, tasks.reserve(entry));
        assertNotSame(old, replacement);
        assertFalse(tasks.start(old));
        assertFalse(tasks.rejected(old));
        assertFalse(tasks.finished(old));
        assertEquals(1, tasks.size());
        assertTrue(tasks.start(replacement));
        assertFalse(tasks.finished(old));
        assertTrue(tasks.finished(replacement));
    }

    @Test
    void anotherRegistryCannotUseTheTicketEvenForTheSameReservation() {
        SshTerminalCleanupTasks first = new SshTerminalCleanupTasks(1);
        SshTerminalCleanupTasks second = new SshTerminalCleanupTasks(1);
        Reservation entry = reservation();
        Ticket firstTicket = assertInstanceOf(Ticket.class, first.reserve(entry));
        Ticket secondTicket = assertInstanceOf(Ticket.class, second.reserve(entry));
        assertFalse(first.start(secondTicket));
        assertFalse(first.rejected(secondTicket));
        assertFalse(first.finished(secondTicket));
        assertEquals(1, first.size());
        assertEquals(1, second.size());
        assertTrue(first.rejected(firstTicket));
        assertTrue(second.rejected(secondTicket));
    }

    @Test
    void concurrentRegistrationOfOneOperationGrantsExactlyOneTicket() throws Exception {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(4);
        Reservation entry = reservation();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Admission>> submissions = new ArrayList<>();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                submissions.add(workers.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return tasks.reserve(entry);
                }));
            }
            start.countDown();
            List<Ticket> granted = new ArrayList<>();
            for (Future<Admission> submission : submissions) {
                Admission result = submission.get(5, TimeUnit.SECONDS);
                if (result instanceof Ticket ticket) {
                    granted.add(ticket);
                } else {
                    assertSame(Rejection.ALREADY_REGISTERED, result);
                }
            }
            assertEquals(1, granted.size());
            assertEquals(1, tasks.size());
            assertTrue(tasks.rejected(granted.getFirst()));
        } finally {
            start.countDown();
        }
    }

    @Test
    void concurrentDifferentOperationsCannotExceedCapacity() throws Exception {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Admission>> submissions = new ArrayList<>();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                Reservation entry = reservation();
                submissions.add(workers.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return tasks.reserve(entry);
                }));
            }
            start.countDown();
            List<Ticket> granted = new ArrayList<>();
            for (Future<Admission> submission : submissions) {
                Admission result = submission.get(5, TimeUnit.SECONDS);
                if (result instanceof Ticket ticket) {
                    granted.add(ticket);
                } else {
                    assertSame(Rejection.CAPACITY_EXCEEDED, result);
                }
            }
            assertEquals(4, granted.size());
            assertEquals(4, tasks.size());
            for (Ticket ticket : granted) {
                assertTrue(tasks.start(ticket));
                assertTrue(tasks.finished(ticket));
            }
            assertEquals(0, tasks.size());
        } finally {
            start.countDown();
        }
    }

    @Test
    void startingAndRejectingTheSameTicketHaveOnlyOneWinner() throws Exception {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int round = 0; round < 32; round++) {
                Ticket ticket = assertInstanceOf(Ticket.class, tasks.reserve(reservation()));
                CountDownLatch start = new CountDownLatch(1);
                Future<Boolean> started = workers.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return tasks.start(ticket);
                });
                Future<Boolean> rejected = workers.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return tasks.rejected(ticket);
                });
                start.countDown();
                boolean didStart = started.get(5, TimeUnit.SECONDS);
                boolean didReject = rejected.get(5, TimeUnit.SECONDS);
                assertNotEquals(didStart, didReject);
                assertEquals(didStart ? 1 : 0, tasks.size());
                if (didStart) {
                    assertTrue(tasks.finished(ticket));
                }
                assertEquals(0, tasks.size());
            }
        }
    }

    @Test
    void finishingTheTaskDoesNotReleaseAStreamWhoseCleanupFailed() {
        SshTerminalStreamRegistry streams = new SshTerminalStreamRegistry(1);
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        Reservation entry = assertInstanceOf(Reservation.class,
            streams.reserve(UUID.randomUUID(), SshSessionId.newId()));
        Opened opened = new Opened(SshTerminalId.newId(), entry.sessionId(), new SshTerminalSize(80, 24));
        streams.publishOpened(entry, opened, Long.MAX_VALUE);
        Ticket ticket = assertInstanceOf(Ticket.class, tasks.reserve(entry));
        assertTrue(tasks.start(ticket));
        CloseHandle close = streams.beginClose(entry, CloseReason.EXPLICIT).orElseThrow();
        assertTrue(streams.failClose(close, new IllegalStateException("Synthetic cleanup failure")));
        assertTrue(tasks.finished(ticket));
        assertEquals(0, tasks.size());
        assertEquals(1, streams.size());
        assertSame(entry, streams.findOwned(entry.callerSessionId(), opened.terminalId()).orElseThrow());
    }

    @Test
    void ticketTextDoesNotRevealResourceIdentifiers() {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        Ticket ticket = assertInstanceOf(Ticket.class, tasks.reserve(reservation()));
        assertEquals("TerminalCleanupTicket[redacted]", ticket.toString());
    }

    private static Reservation reservation() {
        return new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId());
    }
}
