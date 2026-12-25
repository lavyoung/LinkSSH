package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.future.CloseFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证终端端口打开、资源转交及构造失败后的诊断与补偿边界。
 *
 * <p>通过会话与 Shell 替身验证失败时序，不连接个人主机或读取凭据。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(10)
class ApacheMinaTerminalAdapterTest {
    private static final Duration WAIT = Duration.ofSeconds(3);
    private final ApacheMinaSshSessionAdapter sessions = mock(ApacheMinaSshSessionAdapter.class);
    private final SshSessionId sessionId = SshSessionId.newId();
    private final SshTerminalSize size = new SshTerminalSize(80, 24);

    @Test
    void shouldRejectMissingDependenciesAndInvalidCleanupBudgetsBeforeOpeningShell() {
        assertThrows(NullPointerException.class, () -> new ApacheMinaTerminalAdapter(null, 8, WAIT));
        assertThrows(NullPointerException.class, () -> new ApacheMinaTerminalAdapter(sessions, 8, null));
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofNanos(-1), Duration.ofSeconds(Long.MAX_VALUE))) {
            assertThrows(IllegalArgumentException.class,
                () -> new ApacheMinaTerminalAdapter(sessions, 8, invalid));
        }
        verifyNoInteractions(sessions);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 1048577, Integer.MAX_VALUE})
    void shouldRejectInvalidBufferCapacityBeforeOpeningShell(int capacity) {
        assertThrows(IllegalArgumentException.class,
            () -> new ApacheMinaTerminalAdapter(sessions, capacity, WAIT));
        verifyNoInteractions(sessions);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 1048576})
    void shouldAcceptCapacityBoundariesWithoutOpeningShell(int capacity) {
        assertDoesNotThrow(() -> new ApacheMinaTerminalAdapter(sessions, capacity, WAIT));
        verifyNoInteractions(sessions);
    }

    @Test
    void shouldRejectInvalidOpenArgumentsBeforeCallingSessionAdapter() {
        SshTerminalPort port = port();
        assertThrows(NullPointerException.class, () -> port.open(null, size, WAIT));
        assertThrows(NullPointerException.class, () -> port.open(sessionId, null, WAIT));
        assertThrows(NullPointerException.class, () -> port.open(sessionId, size, null));
        assertThrows(IllegalArgumentException.class, () -> port.open(sessionId, size, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> port.open(sessionId, size, Duration.ofNanos(-1)));
        verifyNoInteractions(sessions);
    }

    @Test
    void shouldReturnEmptyWhenParentSessionIsUnavailable() throws Exception {
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.empty());
        assertTrue(port().open(sessionId, size, WAIT).isEmpty());
        verify(sessions).openShell(sessionId, size, WAIT);
        verifyNoMoreInteractions(sessions);
    }

    @Test
    void shouldPreserveIoFailureAsCauseWithoutTurningItIntoUnavailable() throws Exception {
        IOException original = new IOException("Synthetic opening failure");
        when(sessions.openShell(sessionId, size, WAIT)).thenThrow(original);
        UncheckedIOException failure = assertThrows(UncheckedIOException.class,
            () -> port().open(sessionId, size, WAIT));
        assertSame(original, failure.getCause());
        verify(sessions).openShell(sessionId, size, WAIT);
        verifyNoMoreInteractions(sessions);
    }

    @Test
    void shouldPropagateInterruptedOpeningWithoutWrapping() throws Exception {
        InterruptedException original = new InterruptedException("Synthetic opening interruption");
        when(sessions.openShell(sessionId, size, WAIT)).thenThrow(original);
        assertSame(original, assertThrows(InterruptedException.class,
            () -> port().open(sessionId, size, WAIT)));
        verify(sessions).openShell(sessionId, size, WAIT);
        verifyNoMoreInteractions(sessions);
    }

    @Test
    void shouldTransferSuccessfulChannelToCallerWithoutClosingParent() throws Exception {
        ChannelShell shell = openedShell();
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        SshTerminalPort.Channel terminal = port().open(sessionId, size, WAIT).orElseThrow();
        try {
            verify(shell, never()).close(anyBoolean());
            assertEquals(SshTerminalManagement.ReadState.END_OF_STREAM, terminal.read(0, 8, WAIT));
        } finally {
            terminal.close(WAIT);
        }
        verify(shell).close(false);
        verify(sessions).openShell(sessionId, size, WAIT);
        verifyNoMoreInteractions(sessions);
    }

    @Test
    void shouldReleaseCompleteTerminalWhenParentListenerRegistrationFails() throws Exception {
        ChannelShell shell = openedShell();
        ByteArrayInputStream source = spy(new ByteArrayInputStream(new byte[0]));
        when(shell.getInvertedOut()).thenReturn(source);
        ClientSession parent = shell.getClientSession();
        IllegalStateException original = new IllegalStateException("Synthetic listener registration failure");
        doThrow(original).when(parent).addCloseFutureListener(any());
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        assertSame(original, assertThrows(IllegalStateException.class,
            () -> port().open(sessionId, size, WAIT)));
        verify(source).close();
        verify(shell).close(false);
        verify(parent, never()).close(anyBoolean());
    }

    @Test
    void shouldCloseTerminalBeforeReturningEmptyWhenActualParentIsNoLongerOpen() throws Exception {
        ChannelShell shell = openedShell();
        ClientSession parent = shell.getClientSession();
        when(parent.isOpen()).thenReturn(false);
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        assertTrue(port().open(sessionId, size, WAIT).isEmpty());
        verify(shell).close(false);
        verify(parent).addCloseFutureListener(any());
        verify(parent).removeCloseFutureListener(any());
        verify(parent, never()).close(anyBoolean());
    }

    @Test
    void shouldReleaseCompleteTerminalWhenOpenedShellHasNoParent() throws Exception {
        ChannelShell shell = openedShell();
        ByteArrayInputStream source = spy(new ByteArrayInputStream(new byte[0]));
        when(shell.getInvertedOut()).thenReturn(source);
        when(shell.getClientSession()).thenReturn(null);
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        assertThrows(NullPointerException.class, () -> port().open(sessionId, size, WAIT));
        verify(source).close();
        verify(shell).close(false);
    }

    @Test
    void shouldCloseCandidateAndRethrowOriginalWhenWrappingFails() throws Exception {
        ChannelShell shell = openedShell();
        IllegalStateException original = new IllegalStateException("Synthetic stream setup failure");
        when(shell.getInvertedIn()).thenThrow(original);
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        assertSame(original, assertThrows(IllegalStateException.class,
            () -> port().open(sessionId, size, WAIT)));
        verify(shell).close(false);
        verify(shell, never()).close(true);
        verify(sessions).openShell(sessionId, size, WAIT);
        verifyNoMoreInteractions(sessions);
    }

    @Test
    void shouldKeepCleanupAndForceFailuresAttachedToOriginalFailure() throws Exception {
        ChannelShell shell = openedShell();
        IllegalStateException original = new IllegalStateException("Synthetic stream setup failure");
        IllegalArgumentException cleanup = new IllegalArgumentException("Synthetic protocol close failure");
        IllegalStateException force = new IllegalStateException("Synthetic force close failure");
        when(shell.getInvertedIn()).thenThrow(original);
        when(shell.close(false)).thenThrow(cleanup);
        when(shell.close(true)).thenThrow(force);
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        assertSame(original, assertThrows(IllegalStateException.class,
            () -> port().open(sessionId, size, WAIT)));
        assertArrayEquals(new Throwable[]{cleanup}, original.getSuppressed());
        assertArrayEquals(new Throwable[]{force}, cleanup.getSuppressed());
        verify(shell).close(false);
        verify(shell).close(true);
    }

    @Test
    void shouldForceCloseCandidateWhenCompensationWaitExpires() throws Exception {
        ChannelShell shell = openedShell();
        IllegalStateException original = new IllegalStateException("Synthetic stream setup failure");
        CloseFuture pending = mock(CloseFuture.class);
        when(shell.getInvertedIn()).thenThrow(original);
        when(shell.close(false)).thenReturn(pending);
        when(pending.await(anyLong(), eq(TimeUnit.NANOSECONDS))).thenReturn(false);
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        assertSame(original, assertThrows(IllegalStateException.class,
            () -> port().open(sessionId, size, WAIT)));
        assertEquals(1, original.getSuppressed().length);
        assertInstanceOf(IOException.class, original.getSuppressed()[0]);
        verify(shell).close(true);
    }

    @Test
    void shouldRetainInterruptFlagWhileCompensatingWrappingFailure() throws Exception {
        ChannelShell shell = openedShell();
        IllegalStateException original = new IllegalStateException("Synthetic stream setup failure");
        when(shell.getInvertedIn()).thenThrow(original);
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        try {
            Thread.currentThread().interrupt();
            assertSame(original, assertThrows(IllegalStateException.class,
                () -> port().open(sessionId, size, WAIT)));
            assertTrue(Thread.currentThread().isInterrupted());
            verify(shell).close(false);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void shouldCompensateAndPropagateWrappingError() throws Exception {
        ChannelShell shell = openedShell();
        AssertionError original = new AssertionError("Synthetic wrapping error");
        when(shell.getInvertedIn()).thenThrow(original);
        when(sessions.openShell(sessionId, size, WAIT)).thenReturn(Optional.of(shell));
        assertSame(original, assertThrows(AssertionError.class,
            () -> port().open(sessionId, size, WAIT)));
        verify(shell).close(false);
    }

    private SshTerminalPort port() {
        return new ApacheMinaTerminalAdapter(sessions, 8, WAIT);
    }

    private static ChannelShell openedShell() {
        ChannelShell shell = mock(ChannelShell.class);
        ClientSession parent = mock(ClientSession.class);
        when(parent.isOpen()).thenReturn(true);
        when(parent.isAuthenticated()).thenReturn(true);
        when(shell.getClientSession()).thenReturn(parent);
        CloseFuture closed = mock(CloseFuture.class);
        when(closed.isClosed()).thenReturn(true);
        when(shell.isOpen()).thenReturn(true);
        when(shell.getInvertedIn()).thenReturn(new ByteArrayOutputStream());
        when(shell.getInvertedOut()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(shell.close(false)).thenReturn(closed);
        return shell;
    }
}
