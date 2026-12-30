package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Output;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.ReadState;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.WriteResult;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证终端实际行为与资源边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(15)
class SshTerminalTransferOwnershipTest {

    @Test
    void rejectedSecondTaskCannotPublishReadyOrLoseTheAcceptedInputTask() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.io.setMaxPoolSize(1);
            f.open();
            f.attachment = f.service.beginAttach(f.caller, f.terminal).orElseThrow();
            assertFalse(f.service.attach(f.attachment, f.socket));
            await().atMost(Duration.ofSeconds(2)).until(() -> f.registry.size() == 0);
            assertTrue(f.text.isEmpty());
            verify(f.diagnostics, times(1)).recordTransferFailure(any(), any());
        }
    }

    @Test
    void cancellationKeepsCapacityUntilTheActualReadBodyHasExited() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport(Duration.ofSeconds(2),
            Duration.ofMillis(80), Duration.ofSeconds(2), Duration.ofSeconds(15), Duration.ofSeconds(10))) {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(f.terminals.read(any(), any(), anyLong(), anyInt(), any())).thenAnswer(call -> {
                entered.countDown();
                while (release.getCount() != 0) {
                    try {
                        release.await();
                    } catch (InterruptedException ignored) {
                    }
                }
                return ReadState.IDLE;
            });
            try {
                f.openAndAttach();
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                assertNotNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
                assertEquals(1, f.registry.size());
                release.countDown();
                await().atMost(Duration.ofSeconds(1)).until(() -> f.io.getActiveCount() == 0);
                assertNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
                assertEquals(0, f.registry.size());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void rejectedInputCopyIsClosedWhileBorrowedInputRemainsValidUntilWriteReturns() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<SshTerminalData> borrowed = new AtomicReference<>();
            doAnswer(call -> {
                borrowed.set(call.getArgument(2));
                entered.countDown();
                assertTrue(release.await(2, TimeUnit.SECONDS));
                assertEquals(1, borrowed.get().size());
                return WriteResult.WRITTEN;
            }).when(f.terminals).write(any(), any(), any(), any());
            try {
                f.openAndAttach();
                f.input(1, new byte[]{1});
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                SshTerminalBinaryCodec.Frame rejected;
                try (SshTerminalData data = SshTerminalData.copyOf(new byte[]{2}, 0, 1)) {
                    rejected = SshTerminalBinaryCodec.decode(ByteBuffer.wrap(
                            SshTerminalBinaryCodec.encode(SshTerminalBinaryCodec.Kind.INPUT, 2, data)),
                        SshTerminalBinaryCodec.Kind.INPUT);
                }
                assertThrows(IllegalArgumentException.class, () -> f.stream().input(rejected));
                assertThrows(IllegalStateException.class, () -> rejected.data().size());
                assertEquals(1, borrowed.get().size());
                release.countDown();
                f.awaitText("INPUT_WRITTEN");
                await().atMost(Duration.ofSeconds(1)).untilAsserted(() ->
                    assertThrows(IllegalStateException.class, () -> borrowed.get().size()));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void outputCopyStaysOwnedUntilAckAndIsThenClosed() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            SshTerminalData output = SshTerminalData.copyOf(new byte[]{7}, 0, 1);
            AtomicBoolean delivered = new AtomicBoolean();
            when(f.terminals.read(any(), any(), anyLong(), anyInt(), any())).thenAnswer(call -> {
                if (delivered.compareAndSet(false, true)) return new Output(0, 1, output);
                Thread.sleep(10);
                return ReadState.IDLE;
            });
            f.openAndAttach();
            f.awaitOutput();
            assertEquals(1, output.size());
            f.control("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"1\"}");
            await().atMost(Duration.ofSeconds(1)).untilAsserted(() ->
                assertThrows(IllegalStateException.class, output::size));
        }
    }

    @Test
    void pendingResizeIsCoalescedBehindTheCurrentWrite() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                entered.countDown();
                release.await(2, TimeUnit.SECONDS);
                return WriteResult.WRITTEN;
            }).when(f.terminals).write(any(), any(), any(), any());
            try {
                f.openAndAttach();
                f.input(1, new byte[]{1});
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                f.control("{\"type\":\"RESIZE\",\"columns\":120,\"rows\":40}");
                f.control("{\"type\":\"RESIZE\",\"columns\":140,\"rows\":50}");
                release.countDown();
                f.awaitText("RESIZED");
                assertEquals(new SshTerminalSize(140, 50), f.resized.get());
                verify(f.terminals, times(1)).resize(any(), any(), any(), any());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void temporaryCleanupRejectionKeepsOwnershipAndCanBeResubmittedByCheck() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            CountDownLatch entered = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            Runnable occupied = () -> {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                }
            };
            f.cleanup.execute(occupied);
            f.cleanup.execute(occupied);
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            try {
                f.open();
                CompletableFuture<SshTerminalStreamService.CloseResult> result = f.stream().close(false);
                assertFalse(result.isDone());
                assertEquals(1, f.registry.size());
                f.service.check();
                verify(f.diagnostics, times(1)).recordCheckFailure(any(), any(), any());
                release.countDown();
                await().atMost(Duration.ofSeconds(1)).until(() -> f.cleanup.getActiveCount() == 0);
                f.service.check();
                assertNull(result.get(1, TimeUnit.SECONDS).errorId());
                assertEquals(0, f.registry.size());
            } finally {
                release.countDown();
            }
        }
    }
}
