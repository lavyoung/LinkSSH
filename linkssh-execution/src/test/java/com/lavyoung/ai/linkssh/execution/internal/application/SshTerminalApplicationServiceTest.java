package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.*;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 验证人工终端应用用例的输入约束、可信归属与资源清理。
 *
 * <p>仅使用通道与父连接门面的替身，不读取凭据或连接真实主机。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalApplicationServiceTest {

    private final UUID caller = UUID.randomUUID();
    private final SshSessionId sessionId = SshSessionId.newId();
    private final SshTerminalSize size = new SshTerminalSize(100, 30);
    private final Duration timeout = Duration.ofSeconds(2);
    private final Duration cleanupTimeout = Duration.ofSeconds(5);
    private final SshSessionManagement sessions = mock(SshSessionManagement.class);
    private final SshTerminalPort terminals = mock(SshTerminalPort.class);
    private final SshTerminalPort.Channel channel = mock(SshTerminalPort.Channel.class);
    private final SshTerminalApplicationService service =
        new SshTerminalApplicationService(sessions, terminals, 1, cleanupTimeout);

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void shouldRejectInvalidOpenCommandBudgetBeforeApplicationEntry(long nanos) {
        assertThrows(IllegalArgumentException.class,
            () -> new SshTerminalManagement.OpenCommand(caller, sessionId, size, Duration.ofNanos(nanos)));
        verifyNoInteractions(sessions, terminals, channel);
    }

    @Test
    void shouldRetainSmallestPositiveOpenCommandBudgetAndRejectMissingBudget() {
        Duration oneNanosecond = Duration.ofNanos(1);
        SshTerminalManagement.OpenCommand command =
            new SshTerminalManagement.OpenCommand(caller, sessionId, size, oneNanosecond);
        assertSame(oneNanosecond, command.timeout());
        assertThrows(NullPointerException.class,
            () -> new SshTerminalManagement.OpenCommand(caller, sessionId, size, null));
    }

    @Test
    void shouldRejectMissingCleanupBudgetBeforeOpeningResources() {
        assertThrows(NullPointerException.class,
            () -> new SshTerminalApplicationService(sessions, terminals, 1, null));
        verifyNoInteractions(sessions, terminals, channel);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void shouldRejectNonPositiveCleanupBudgetBeforeOpeningResources(long seconds) {
        assertThrows(IllegalArgumentException.class,
            () -> new SshTerminalApplicationService(sessions, terminals, 1, Duration.ofSeconds(seconds)));
        verifyNoInteractions(sessions, terminals, channel);
    }

    @Test
    void shouldRejectUnavailableParentBeforeOpeningChannel() throws Exception {
        when(sessions.findStatus(caller, sessionId)).thenReturn(Optional.empty());
        assertEquals(SshTerminalManagement.OpenRejection.SESSION_NOT_AVAILABLE, service.open(command()));
        verifyNoInteractions(terminals, channel);
    }

    @Test
    void shouldDenyForeignOperationsWithoutAccessingChannel() throws Exception {
        prepareOpening();
        SshTerminalManagement.Opened opened = open();
        UUID foreign = UUID.randomUUID();
        try (SshTerminalData input = SshTerminalData.copyOf(new byte[]{1}, 0, 1)) {
            assertEquals(SshTerminalManagement.WriteResult.TERMINAL_NOT_AVAILABLE,
                service.write(foreign, opened.terminalId(), input, timeout));
        }
        assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE,
            service.read(foreign, opened.terminalId(), 0, 32, timeout));
        assertEquals(SshTerminalManagement.ResizeResult.TERMINAL_NOT_AVAILABLE,
            service.resize(foreign, opened.terminalId(), size, timeout));
        service.close(foreign, opened.terminalId(), timeout);
        verifyNoInteractions(channel);
    }

    @Test
    void shouldCloseCandidateBeforeRejectingParentDisconnectedDuringOpening() throws Exception {
        prepareOpening();
        when(sessions.findStatus(caller, sessionId))
            .thenReturn(Optional.of(SshSessionStatus.CONNECTED), Optional.empty());
        assertEquals(SshTerminalManagement.OpenRejection.SESSION_NOT_AVAILABLE, service.open(command()));
        verify(channel).close(cleanupTimeout);
        service.close();
        verify(channel, times(1)).close(any(Duration.class));
    }

    @Test
    void shouldPropagateCleanupFailureDuringRejectionAndKeepRegisteredChannelForRetry() throws Exception {
        prepareOpening();
        when(sessions.findStatus(caller, sessionId))
            .thenReturn(Optional.of(SshSessionStatus.CONNECTED), Optional.empty());
        IllegalStateException original = new IllegalStateException("Synthetic rejection cleanup failure");
        doThrow(original).doNothing().when(channel).close(any(Duration.class));
        assertSame(original, assertThrows(IllegalStateException.class, () -> service.open(command())));
        service.close();
        verify(channel, times(2)).close(any(Duration.class));
    }

    @Test
    void shouldKeepRegistrationOnCloseFailureAndReleaseOnlyAfterSuccessfulRetry() throws Exception {
        prepareOpening();
        SshTerminalManagement.Opened opened = open();
        IllegalStateException failure = new IllegalStateException("Simulated close failure");
        doThrow(failure).doNothing().when(channel).close(timeout);
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> service.close(caller, opened.terminalId(), timeout)));
        assertEquals(SshTerminalManagement.OpenRejection.ALREADY_OPEN, service.open(command()));
        service.close(caller, opened.terminalId(), timeout);
        service.close(caller, opened.terminalId(), timeout);
        verify(channel, times(2)).close(timeout);
        assertNotEquals(opened.terminalId(), open().terminalId());
    }

    @Test
    void shouldTransferOutputOwnershipAndCloseOnlyAfterEndOfStream() throws Exception {
        prepareOpening();
        SshTerminalManagement.Opened opened = open();
        try (SshTerminalManagement.Output output = new SshTerminalManagement.Output(
            0, 2, SshTerminalData.copyOf(new byte[]{1, 2}, 0, 2))) {
            when(channel.read(0, 32, timeout)).thenReturn(output);
            assertSame(output, service.read(caller, opened.terminalId(), 0, 32, timeout));
            assertEquals(2, output.data().size());
            verify(channel, never()).close(any());
        }
        when(channel.read(2, 32, timeout)).thenReturn(SshTerminalManagement.ReadState.END_OF_STREAM);
        assertEquals(SshTerminalManagement.ReadState.END_OF_STREAM,
            service.read(caller, opened.terminalId(), 2, 32, timeout));
        verify(channel).close(cleanupTimeout);
        assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE,
            service.read(caller, opened.terminalId(), 2, 32, timeout));
    }

    @Test
    void shouldPreserveWriteFailureAndSuppressedCleanupWithoutClosingBorrowedInput() throws Exception {
        prepareOpening();
        SshTerminalManagement.Opened opened = open();
        IllegalStateException primary = new IllegalStateException("Simulated input failure");
        IllegalStateException cleanup = new IllegalStateException("Simulated cleanup failure");
        try (SshTerminalData input = SshTerminalData.copyOf(new byte[]{1}, 0, 1)) {
            when(channel.write(input, timeout)).thenThrow(primary);
            doThrow(cleanup).when(channel).close(cleanupTimeout);
            assertSame(primary, assertThrows(IllegalStateException.class,
                () -> service.write(caller, opened.terminalId(), input, timeout)));
            assertArrayEquals(new Throwable[]{cleanup}, primary.getSuppressed());
            assertEquals(1, input.size());
        }
        assertEquals(SshTerminalManagement.OpenRejection.ALREADY_OPEN, service.open(command()));
    }

    @Test
    void shouldAllowInputWhileOutputReadIsWaiting() throws Exception {
        prepareOpening();
        SshTerminalId terminalId = open().terminalId();
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch finishRead = new CountDownLatch(1);
        when(channel.read(0, 32, timeout)).thenAnswer(invocation -> {
            reading.countDown();
            assertTrue(finishRead.await(5, TimeUnit.SECONDS));
            return SshTerminalManagement.ReadState.IDLE;
        });
        try (SshTerminalData input = SshTerminalData.copyOf(new byte[]{1}, 0, 1);
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            when(channel.write(input, timeout)).thenReturn(SshTerminalManagement.WriteResult.WRITTEN);
            try {
                Future<SshTerminalManagement.ReadResult> read = executor.submit(
                    () -> service.read(caller, terminalId, 0, 32, timeout));
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                Future<SshTerminalManagement.WriteResult> write = executor.submit(
                    () -> service.write(caller, terminalId, input, timeout));
                assertEquals(SshTerminalManagement.WriteResult.WRITTEN, write.get(5, TimeUnit.SECONDS));
                finishRead.countDown();
                assertEquals(SshTerminalManagement.ReadState.IDLE, read.get(5, TimeUnit.SECONDS));
            } finally {
                finishRead.countDown();
            }
        }
    }

    private SshTerminalManagement.OpenCommand command() {
        return new SshTerminalManagement.OpenCommand(caller, sessionId, size, timeout);
    }

    private SshTerminalManagement.Opened open() throws InterruptedException {
        return assertInstanceOf(SshTerminalManagement.Opened.class, service.open(command()));
    }

    private void prepareOpening() throws InterruptedException {
        when(sessions.findStatus(caller, sessionId)).thenReturn(Optional.of(SshSessionStatus.CONNECTED));
        when(terminals.open(sessionId, size, timeout)).thenReturn(Optional.of(channel));
    }
}
