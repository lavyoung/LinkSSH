package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 验证流持有原始数据连接、关闭回调确认及共享清理预算，不建立真实网络连接。
 *
 * <p>保留真实流服务、注册表和清理协调器，只替换 Execution 与 WebSocket 边界。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalConnectionOwnershipTest {

    private static final Duration BUDGET = Duration.ofSeconds(2);
    private final UUID caller = UUID.randomUUID();
    private final SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
    private final SshTerminalManagement terminals = mock(SshTerminalManagement.class);
    private final SshTerminalStreamService streams = new SshTerminalStreamService(registry, terminals);
    private final WebSocketSession socket = mock(WebSocketSession.class);
    private Opened opened;
    private Attachment attachment;

    @BeforeEach
    void publishAndReserveAnOwnedCandidate() {
        Reservation reservation = assertInstanceOf(Reservation.class, registry.reserve(caller, SshSessionId.newId()));
        opened = new Opened(SshTerminalId.newId(), reservation.sessionId(), new SshTerminalSize(80, 24));
        registry.publishOpened(reservation, opened, TimeUnit.SECONDS.toNanos(30));
        attachment = streams.beginAttach(caller, opened.terminalId(), ignored -> true).orElseThrow();
        when(socket.isOpen()).thenReturn(true);
    }

    @Test
    void invalidCallbackArgumentsCannotChangeCandidateOwnership() {
        assertThrows(NullPointerException.class, () -> streams.completeAttach(attachment, null, ignored -> true));
        assertThrows(NullPointerException.class, () -> streams.connectionClosed(null, socket));
        assertThrows(NullPointerException.class, () -> streams.connectionClosed(attachment, null));
        activate();
        verifyNoInteractions(terminals);
    }

    @Test
    void confirmedTerminalAndSocketCloseReleaseTheSlotOnlyOnce() throws Exception {
        activate();
        acknowledgeOnClose();
        doAnswer(call -> {
            assertFalse(Thread.holdsLock(registry));
            assertEquals(1, registry.size());
            return null;
        }).when(terminals).close(any(), any(), any());
        streams.close(caller, opened.terminalId(), BUDGET);
        streams.close(caller, opened.terminalId(), BUDGET);
        assertEquals(0, registry.size());
        verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        verify(socket).close(CloseStatus.NORMAL);
        assertFalse(streams.connectionClosed(attachment, socket));
    }

    @Test
    void closeReturnAndIsOpenFalseDoNotReplaceAClosingCallback() throws Exception {
        activate();
        when(socket.isOpen()).thenReturn(false);
        assertThrows(TimeoutException.class,
            () -> streams.close(caller, opened.terminalId(), Duration.ofMillis(30)));
        assertEquals(1, registry.size());
        assertTrue(registry.findOwned(caller, opened.terminalId()).isPresent());
        assertTrue(streams.connectionClosed(attachment, socket));
        assertFalse(streams.connectionClosed(attachment, socket));
        streams.close(caller, opened.terminalId(), BUDGET);
        assertEquals(0, registry.size());
        verify(socket).close(CloseStatus.NORMAL);
    }

    @Test
    void onlyTheOriginalSocketCallbackCanUnblockTheCloseOwner() throws Exception {
        activate();
        CountDownLatch requested = new CountDownLatch(1);
        doAnswer(call -> {
            assertFalse(Thread.holdsLock(registry));
            requested.countDown();
            return null;
        }).when(socket).close(any(CloseStatus.class));
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> closing = workers.submit(() -> {
                streams.close(caller, opened.terminalId(), BUDGET);
                return null;
            });
            try {
                assertTrue(requested.await(1, TimeUnit.SECONDS));
                assertFalse(streams.connectionClosed(attachment, mock(WebSocketSession.class)));
                Attachment copy = new Attachment(attachment.reservation(), attachment.terminalId(), attachment.connectionId());
                assertFalse(streams.connectionClosed(copy, socket));
                assertFalse(closing.isDone());
                assertEquals(1, registry.size());
            } finally {
                streams.connectionClosed(attachment, socket);
            }
            closing.get(3, TimeUnit.SECONDS);
        }
        assertEquals(0, registry.size());
    }

    @Test
    void callbackBeforeActivationInvalidatesThatCandidateWithoutClaimingTheSocket() {
        assertFalse(streams.connectionClosed(attachment, socket));
        assertFalse(streams.completeAttach(attachment, socket, ignored -> true));
        Attachment retried = streams.beginAttach(caller, opened.terminalId(), ignored -> true).orElseThrow();
        assertNotSame(attachment, retried);
        assertTrue(streams.completeAttach(retried, socket, ignored -> true));
        assertFalse(streams.connectionClosed(attachment, socket));
        assertTrue(streams.connectionClosed(retried, socket));
        assertEquals(1, registry.size());
        verifyNoInteractions(terminals);
    }

    @Test
    void failedActivationDoesNotMakeTheFlowOwnAnAlreadyClosedSocket() throws Exception {
        when(socket.isOpen()).thenReturn(false);
        assertFalse(streams.completeAttach(attachment, socket, ignored -> true));
        assertTrue(streams.abortAttach(attachment));
        streams.close(caller, opened.terminalId(), BUDGET);
        assertEquals(0, registry.size());
        verify(socket, never()).close(any(CloseStatus.class));
    }

    @Test
    void terminalFailureStillClosesSocketAndRetryReusesItsConfirmedCloseFact() throws Exception {
        activate();
        acknowledgeOnClose();
        IllegalStateException raw = new IllegalStateException("Synthetic terminal cleanup failure");
        doThrow(raw).when(terminals).close(any(), any(), any());
        assertSame(raw, assertThrows(IllegalStateException.class,
            () -> streams.close(caller, opened.terminalId(), BUDGET)));
        assertEquals(1, registry.size());
        verify(socket).close(CloseStatus.NORMAL);
        doNothing().when(terminals).close(any(), any(), any());
        streams.close(caller, opened.terminalId(), BUDGET);
        assertEquals(0, registry.size());
        verify(socket).close(CloseStatus.NORMAL);
    }

    @Test
    void failuresFromBothResourcesKeepTheFullOriginalChainAndTheSlot() throws Exception {
        activate();
        IllegalArgumentException cause = new IllegalArgumentException("Synthetic terminal cause");
        IllegalStateException primary = new IllegalStateException("Synthetic terminal failure", cause);
        IOException secondary = new IOException("Synthetic socket cleanup failure");
        doThrow(primary).when(terminals).close(any(), any(), any());
        doThrow(secondary).when(socket).close(any(CloseStatus.class));
        IllegalStateException observed = assertThrows(IllegalStateException.class,
            () -> streams.close(caller, opened.terminalId(), BUDGET));
        assertSame(primary, observed);
        assertSame(cause, observed.getCause());
        assertArrayEquals(new Throwable[]{secondary}, observed.getSuppressed());
        assertEquals(1, registry.size());
    }

    @Test
    void socketIoFailureIsWrappedWithoutLosingItsCauseAndCanBeRetried() throws Exception {
        activate();
        IOException raw = new IOException("Synthetic socket close failure");
        doThrow(raw).when(socket).close(any(CloseStatus.class));
        UncheckedIOException observed = assertThrows(UncheckedIOException.class,
            () -> streams.close(caller, opened.terminalId(), BUDGET));
        assertSame(raw, observed.getCause());
        assertEquals(1, registry.size());
        acknowledgeOnClose();
        streams.close(caller, opened.terminalId(), BUDGET);
        assertEquals(0, registry.size());
        verify(socket, times(2)).close(CloseStatus.NORMAL);
    }

    @Test
    void aCloseRequestFailureStillRetainsTheSlotEvenWhenTheCallbackArrived() throws Exception {
        activate();
        IOException raw = new IOException("Synthetic post-callback close failure");
        doAnswer(call -> {
            streams.connectionClosed(attachment, socket);
            throw raw;
        }).when(socket).close(any(CloseStatus.class));
        assertSame(raw, assertThrows(UncheckedIOException.class,
            () -> streams.close(caller, opened.terminalId(), BUDGET)).getCause());
        assertEquals(1, registry.size());
        streams.close(caller, opened.terminalId(), BUDGET);
        assertEquals(0, registry.size());
        verify(socket).close(CloseStatus.NORMAL);
    }

    @Test
    void aFatalSocketCleanupFailureTakesPrecedenceAndRetainsTheTerminalFailure() throws Exception {
        activate();
        IllegalStateException primary = new IllegalStateException("Synthetic terminal failure");
        AssertionError fatal = new AssertionError("Synthetic fatal socket failure");
        doThrow(primary).when(terminals).close(any(), any(), any());
        doThrow(fatal).when(socket).close(any(CloseStatus.class));
        AssertionError observed = assertThrows(AssertionError.class,
            () -> streams.close(caller, opened.terminalId(), BUDGET));
        assertSame(fatal, observed);
        assertArrayEquals(new Throwable[]{primary}, observed.getSuppressed());
        assertEquals(1, registry.size());
    }

    @Test
    void interruptionStillAttemptsSocketCleanupAndRestoresTheInterruptFlag() throws Exception {
        activate();
        acknowledgeOnClose();
        InterruptedException raw = new InterruptedException("Synthetic terminal interruption");
        doThrow(raw).when(terminals).close(any(), any(), any());
        try {
            assertSame(raw, assertThrows(InterruptedException.class,
                () -> streams.close(caller, opened.terminalId(), BUDGET)));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, registry.size());
            verify(socket).close(CloseStatus.NORMAL);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptionWhileWaitingDoesNotCancelTheSharedClosingFact() throws Exception {
        activate();
        CountDownLatch requested = new CountDownLatch(1);
        doAnswer(call -> {
            requested.countDown();
            return null;
        }).when(socket).close(any(CloseStatus.class));
        Future<?> closing;
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            closing = workers.submit(() -> {
                try {
                    streams.close(caller, opened.terminalId(), BUDGET);
                    throw new AssertionError("Expected interruption");
                } catch (InterruptedException expected) {
                    assertTrue(Thread.currentThread().isInterrupted());
                }
                return null;
            });
            try {
                assertTrue(requested.await(1, TimeUnit.SECONDS));
                workers.shutdownNow();
                closing.get(3, TimeUnit.SECONDS);
                assertEquals(1, registry.size());
            } finally {
                streams.connectionClosed(attachment, socket);
            }
        }
        streams.close(caller, opened.terminalId(), BUDGET);
        assertEquals(0, registry.size());
        verify(socket).close(CloseStatus.NORMAL);
    }

    @Test
    void shutdownContinuesToAcceptTheOriginalConnectionsClosingCallback() throws Exception {
        activate();
        acknowledgeOnClose();
        registry.beginShutdown();
        streams.close(attachment.reservation(), CloseReason.SHUTDOWN, BUDGET);
        assertEquals(0, registry.size());
        verify(socket).close(CloseStatus.NORMAL);
        assertFalse(streams.connectionClosed(attachment, socket));
    }

    @Test
    void anOldOperationCannotConfirmAReplacementConnectionUsingTheSameTerminalId() throws Exception {
        activate();
        acknowledgeOnClose();
        streams.close(caller, opened.terminalId(), BUDGET);
        Reservation replacement = assertInstanceOf(Reservation.class, registry.reserve(caller, SshSessionId.newId()));
        registry.publishOpened(replacement, new Opened(opened.terminalId(), replacement.sessionId(), opened.size()),
            TimeUnit.SECONDS.toNanos(30));
        Attachment current = streams.beginAttach(caller, opened.terminalId(), ignored -> true).orElseThrow();
        WebSocketSession replacementSocket = mock(WebSocketSession.class);
        when(replacementSocket.isOpen()).thenReturn(true);
        assertTrue(streams.completeAttach(current, replacementSocket, ignored -> true));
        assertFalse(streams.connectionClosed(attachment, socket));
        assertFalse(streams.connectionClosed(current, socket));
        assertTrue(streams.connectionClosed(current, replacementSocket));
        assertEquals(1, registry.size());
    }

    @Test
    void concurrentExplicitClosersShareOneSocketCloseAndOneResult() throws Exception {
        activate();
        CountDownLatch requested = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            requested.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            streams.connectionClosed(attachment, socket);
            return null;
        }).when(socket).close(any(CloseStatus.class));
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> owner = workers.submit(() -> {
                streams.close(caller, opened.terminalId(), BUDGET);
                return null;
            });
            try {
                assertTrue(requested.await(1, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class,
                    () -> streams.close(caller, opened.terminalId(), Duration.ofMillis(20)));
                assertEquals(1, registry.size());
                verify(socket).close(CloseStatus.NORMAL);
            } finally {
                release.countDown();
            }
            owner.get(3, TimeUnit.SECONDS);
        }
        assertEquals(0, registry.size());
        verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        verify(socket).close(CloseStatus.NORMAL);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pendingSocketCloseRetainsTheCleanupTaskUntilItsBodyActuallyExits(boolean fail) throws Exception {
        activate();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        IOException raw = new IOException("Synthetic blocked socket cleanup failure");
        doAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            if (fail) throw raw;
            streams.connectionClosed(attachment, socket);
            return null;
        }).when(socket).close(any(CloseStatus.class));
        SshTerminalCleanupDiagnostics diagnostics = mock(SshTerminalCleanupDiagnostics.class);
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            SshTerminalCleanupCoordinator cleanup = new SshTerminalCleanupCoordinator(1, Duration.ofMillis(200),
                new TaskExecutorAdapter(workers), streams, diagnostics);
            assertTrue(cleanup.submit(attachment.reservation(), CloseReason.EXPLICIT));
            try {
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                TimeUnit.MILLISECONDS.sleep(250);
                assertEquals(0, cleanup.collect());
                assertEquals(1, cleanup.size());
                assertEquals(1, registry.size());
            } finally {
                release.countDown();
            }
            await().atMost(3, TimeUnit.SECONDS).until(() -> {
                cleanup.collect();
                return cleanup.size() == 0;
            });
            assertEquals(fail ? 1 : 0, registry.size());
            if (fail) {
                verify(diagnostics).recordAndGenerateErrorId(any(UncheckedIOException.class),
                    eq(attachment.reservation()), eq(CloseReason.EXPLICIT));
            } else {
                verifyNoInteractions(diagnostics);
            }
        }
    }

    private void activate() {
        assertTrue(streams.completeAttach(attachment, socket, ignored -> true));
    }

    private void acknowledgeOnClose() throws IOException {
        doAnswer(call -> {
            assertFalse(Thread.holdsLock(registry));
            streams.connectionClosed(attachment, socket);
            return null;
        }).when(socket).close(any(CloseStatus.class));
    }
}
