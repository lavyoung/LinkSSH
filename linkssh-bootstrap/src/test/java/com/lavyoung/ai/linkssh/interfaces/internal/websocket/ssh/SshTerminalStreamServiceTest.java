package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

/**
 * 验证终端实际行为与资源边界。
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(15)
class SshTerminalStreamServiceTest {

    @Test
    void invalidAndForeignCloseRequestsCannotChangeTheOwnedStream() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            assertThrows(NullPointerException.class, () -> f.service.close(null, f.terminal, Duration.ofSeconds(1)));
            assertThrows(NullPointerException.class, () -> f.service.close(f.caller, null, Duration.ofSeconds(1)));
            assertThrows(IllegalArgumentException.class, () -> f.service.close(f.caller, f.terminal, Duration.ZERO));
            assertNull(f.service.close(UUID.randomUUID(), f.terminal, Duration.ofSeconds(1)).errorId());
            assertNull(f.service.close(f.caller, SshTerminalId.newId(), Duration.ofSeconds(1)).errorId());
            assertEquals(1, f.registry.size());
            verify(f.terminals, never()).close(any(), any(), any());
        }
    }

    @Test
    void concurrentClosersWaitForOneCleanupAndReleaseAfterExecutionReturns() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport();
             ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            f.open();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                assertTrue(Thread.currentThread().isVirtual());
                assertFalse(Thread.holdsLock(f.registry));
                entered.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
                return null;
            }).when(f.terminals).close(any(), any(), any());
            try {
                Future<SshTerminalStreamService.CloseResult> first = callers.submit(() ->
                    f.service.close(f.caller, f.terminal, Duration.ofSeconds(2)));
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                Future<SshTerminalStreamService.CloseResult> second = callers.submit(() ->
                    f.service.close(f.caller, f.terminal, Duration.ofSeconds(2)));
                assertEquals(1, f.registry.size());
                assertFalse(first.isDone());
                release.countDown();
                assertNull(first.get(2, TimeUnit.SECONDS).errorId());
                assertNull(second.get(2, TimeUnit.SECONDS).errorId());
                verify(f.terminals, times(1)).close(any(), any(), any());
                assertEquals(0, f.registry.size());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void waiterTimeoutDoesNotCancelOrRepeatTheSharedCleanup() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                assertTrue(release.await(2, TimeUnit.SECONDS));
                return null;
            })
                .when(f.terminals).close(any(), any(), any());
            try {
                assertThrows(TimeoutException.class, () -> f.service.close(f.caller, f.terminal, Duration.ofMillis(10)));
                assertEquals(1, f.registry.size());
                release.countDown();
                assertNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
                verify(f.terminals, times(1)).close(any(), any(), any());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void cleanupFailureIsRecordedOnceAndOnlyAnExplicitRetryReleasesItsSlot() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            RuntimeException raw = new IllegalStateException("SYNTHETIC_PRIVATE_MESSAGE");
            raw.addSuppressed(new IllegalArgumentException("SYNTHETIC_SUPPRESSED"));
            doThrow(raw).when(f.terminals).close(any(), any(), any());
            SshTerminalStreamService.CloseResult result = f.service.close(f.caller, f.terminal, Duration.ofSeconds(1));
            assertNotNull(result.errorId());
            assertEquals(1, f.registry.size());
            for (int index = 0; index < 5; index++) f.service.check();
            verify(f.terminals, times(1)).close(any(), any(), any());
            verify(f.diagnostics, times(1)).recordAndGenerateErrorId(same(raw), any(), any());
            doNothing().when(f.terminals).close(any(), any(), any());
            assertNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
            assertEquals(0, f.registry.size());
        }
    }

    @Test
    void identityCheckStaysOutsideLocksAndIsRepeatedBeforeActivation() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            Attachment original = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            f.active.set(false);
            assertThrows(SecurityException.class, () -> f.service.attach(original, f.socket));
            assertTrue(f.service.abortAttach(original));
            assertEquals(1, f.registry.size());
            assertThrows(SecurityException.class, () -> f.service.beginAttach(f.caller, f.terminal));
        }
    }

    @Test
    void failedHandshakeCannotReuseAnOldOrEqualCopiedAttachment() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            Attachment old = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            assertTrue(f.service.beginAttach(f.caller, f.terminal).isEmpty());
            assertTrue(f.service.abortAttach(old));
            Attachment current = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            Attachment copy = new Attachment(current.reservation(), current.terminalId(), current.connectionId());
            assertFalse(f.service.abortAttach(old));
            assertFalse(f.service.abortAttach(copy));
            assertFalse(f.service.attach(old, f.socket));
            assertFalse(f.service.attach(copy, f.socket));
            assertTrue(f.service.abortAttach(current));
        }
    }

    @Test
    void closeWaitInterruptionDoesNotCancelAnotherOwnersCleanup() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                release.await(2, TimeUnit.SECONDS);
                return null;
            })
                .when(f.terminals).close(any(), any(), any());
            CompletableFuture<SshTerminalStreamService.CloseResult> original = f.stream().close(false);
            try {
                Thread.currentThread().interrupt();
                assertThrows(InterruptedException.class, () -> f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)));
                assertTrue(Thread.currentThread().isInterrupted());
                assertFalse(original.isCancelled());
            } finally {
                Thread.interrupted();
                release.countDown();
            }
            assertNull(original.get(2, TimeUnit.SECONDS).errorId());
        }
    }
}
