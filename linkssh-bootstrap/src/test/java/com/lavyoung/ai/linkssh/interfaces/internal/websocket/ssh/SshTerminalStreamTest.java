package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 验证终端实际行为与资源边界。
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(15)
class SshTerminalStreamTest {

    @Test
    void rawInputAndControlBytesAreWrittenOnceAndAcknowledged() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            byte[] bytes = {112, 119, 100, 10, 3, 27, 91, 65};
            f.input(1, bytes);
            assertTrue(f.awaitText("INPUT_WRITTEN").contains("\"sequence\":\"1\""));
            assertArrayEquals(bytes, f.written.get());
            f.input(2, new byte[]{9});
            f.awaitText("INPUT_WRITTEN");
            verify(f.terminals, times(2)).write(eq(f.caller), eq(f.terminal), any(), any());
        }
    }

    @Test
    void outputDoesNotAdvanceUntilExactConsumptionAcknowledgement() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            f.output.add(new byte[]{65, 66, 67});
            try (SshTerminalBinaryCodec.Frame frame = SshTerminalBinaryCodec.decode(f.awaitOutput().getPayload(),
                SshTerminalBinaryCodec.Kind.OUTPUT)) {
                byte[] bytes = new byte[frame.data().size()];
                frame.data().copyTo(bytes, 0);
                assertEquals(0, frame.position());
                assertArrayEquals(new byte[]{65, 66, 67}, bytes);
            }
            f.control("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"0\"}");
            assertEquals(List.of(0L), f.readOffsets);
            f.control("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"3\"}");
            await().atMost(Duration.ofSeconds(1)).until(() -> f.readOffsets.contains(3L));
            f.control("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"3\"}");
            assertThrows(IllegalArgumentException.class, () -> f.control("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"2\"}"));
        }
    }

    @Test
    void overrunAcknowledgementCannotConsumeAnyOutput() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            f.output.add(new byte[]{1});
            f.awaitOutput();
            assertThrows(IllegalArgumentException.class, () -> f.control("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"2\"}"));
            assertEquals(List.of(0L), f.readOffsets);
        }
    }

    @Test
    void replayedOrSkippedInputSequencesAreRejected() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            assertThrows(IllegalArgumentException.class, () -> f.input(2, new byte[]{1}));
            f.input(1, new byte[]{1});
            f.awaitText("INPUT_WRITTEN");
            assertThrows(IllegalArgumentException.class, () -> f.input(1, new byte[]{1}));
        }
    }

    @Test
    void resizeUsesTheExistingCharacterDimensionContract() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            f.control("{\"type\":\"RESIZE\",\"columns\":120,\"rows\":40}");
            assertTrue(f.awaitText("RESIZED").contains("\"columns\":120"));
            assertEquals(new SshTerminalSize(120, 40), f.resized.get());
        }
    }

    @Test
    void eofEmitsTheFinalOffsetAndReclaimsTheFlow() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            f.eof.set(true);
            assertTrue(f.awaitText("END").contains("\"nextOffset\":\"0\""));
            await().atMost(Duration.ofSeconds(2)).until(() -> f.registry.size() == 0);
            verifyNoInteractions(f.diagnostics);
        }
    }

    @Test
    void identityExpiryClosesWithoutAcceptingMoreInput() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            f.active.set(false);
            assertThrows(SecurityException.class, () -> f.input(1, new byte[]{1}));
            f.service.check();
            await().atMost(Duration.ofSeconds(2)).until(() -> f.registry.size() == 0);
            verify(f.terminals, never()).write(any(), any(), any(), any());
        }
    }

    @Test
    void acknowledgementDeadlineClosesASlowConsumer() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport(Duration.ofSeconds(2),
            Duration.ofSeconds(1), Duration.ofMillis(80), Duration.ofSeconds(10), Duration.ofSeconds(2))) {
            f.openAndAttach();
            f.output.add(new byte[]{1});
            f.awaitOutput();
            await().atMost(Duration.ofSeconds(2)).until(() -> f.registry.size() == 0);
            assertEquals(List.of(0L), f.readOffsets);
        }
    }

    @Test
    void heartbeatNonceMustMatchTheCurrentOutstandingPing() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport(Duration.ofSeconds(2),
            Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofMillis(50), Duration.ofSeconds(1))) {
            f.openAndAttach();
            String ping = f.awaitText("PING");
            String nonce = tools.jackson.databind.json.JsonMapper.builder().build().readTree(ping).get("nonce").asString();
            assertThrows(IllegalArgumentException.class, () -> f.control(
                "{\"type\":\"PONG\",\"nonce\":\"" + UUID.randomUUID() + "\"}"));
            f.control("{\"type\":\"PONG\",\"nonce\":\"" + nonce + "\"}");
            assertThrows(IllegalArgumentException.class, () -> f.control(
                "{\"type\":\"PONG\",\"nonce\":\"" + nonce + "\"}"));
        }
    }

    @Test
    void missingPongEventuallyReclaimsTheFlow() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport(Duration.ofSeconds(2),
            Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofMillis(30), Duration.ofMillis(80))) {
            f.openAndAttach();
            f.awaitText("PING");
            await().atMost(Duration.ofSeconds(2)).until(() -> f.registry.size() == 0);
        }
    }

    @Test
    void closedAndForeignSocketsCannotDeliverMessages() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.openAndAttach();
            WebSocketSession foreign = mock(WebSocketSession.class);
            assertThrows(IllegalArgumentException.class, () -> f.service.message(f.attachment, foreign, new TextMessage("{}")));
            assertThrows(IllegalArgumentException.class, () -> f.service.message(f.attachment, f.socket, new TextMessage("{}", false)));
            f.service.close(f.caller, f.terminal, Duration.ofSeconds(1));
            assertThrows(IllegalArgumentException.class, () -> f.input(1, new byte[]{1}));
        }
    }
}
