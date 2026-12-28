package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalServerControl.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证服务端控制事件的字段约束、位置范围、尺寸复用与受控失败契约。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalServerControlTest {

    @Test
    void connectionAndHeartbeatIdentifiersAreRequiredAndPreserved() {
        UUID id = UUID.fromString("e5884b1c-630e-47bb-9a77-3ab73051f2e3");
        assertEquals(id, new Ready(id).connectionId());
        assertEquals(id, new Ping(id).nonce());
        assertThrows(NullPointerException.class, () -> new Ready(null));
        assertThrows(NullPointerException.class, () -> new Ping(null));
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 9007199254740993L, Long.MAX_VALUE})
    void writtenInputPreservesTheExactPositiveSequence(long sequence) {
        assertEquals(sequence, new InputWritten(sequence).sequence());
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void writtenInputCannotUseZeroOrNegativeSequences(long sequence) {
        assertThrows(IllegalArgumentException.class, () -> new InputWritten(sequence));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 9007199254740993L, Long.MAX_VALUE})
    void normalEndIncludesAnExactFinalBytePosition(long offset) {
        assertEquals(offset, new End(offset).nextOffset());
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, Long.MIN_VALUE})
    void normalEndCannotHaveANegativePosition(long offset) {
        assertThrows(IllegalArgumentException.class, () -> new End(offset));
    }

    @Test
    void resizedKeepsTheAcceptedSizeAndTheExistingLimits() {
        SshTerminalSize accepted = new SshTerminalSize(120, 32);
        assertSame(accepted, new Resized(accepted).size());
        assertThrows(NullPointerException.class, () -> new Resized(null));
        assertThrows(IllegalArgumentException.class, () -> new Resized(new SshTerminalSize(0, 32)));
        assertThrows(IllegalArgumentException.class,
            () -> new Resized(new SshTerminalSize(120, SshTerminalSize.MAX_ROWS + 1)));
    }

    @Test
    void technicalFailureCannotBeCreatedWithoutARecordedDiagnosticId() {
        assertThrows(NullPointerException.class, () -> new Failure(FailureCode.UNEXPECTED_FAILURE, null));
        assertThrows(NullPointerException.class, () -> new Failure(null, UUID.randomUUID()));
    }

    @Test
    void protocolViolationMayOmitDiagnosticCorrelation() {
        Failure failure = new Failure(FailureCode.PROTOCOL_VIOLATION, null);
        assertEquals(FailureCode.PROTOCOL_VIOLATION, failure.reason());
        assertNull(failure.errorId());
    }

    @ParameterizedTest
    @EnumSource(FailureCode.class)
    void failurePreservesTheProvidedDiagnosticIdWithoutGeneratingAnother(FailureCode reason) {
        UUID recorded = UUID.fromString("e5884b1c-630e-47bb-9a77-3ab73051f2e3");
        Failure failure = new Failure(reason, recorded);
        assertSame(recorded, failure.errorId());
        assertEquals(reason, failure.reason());
    }

    @Test
    void publishedFailureCodesAreExplicitAndUnique() {
        assertEquals("TERMINAL.PROTOCOL_VIOLATION", FailureCode.PROTOCOL_VIOLATION.code());
        assertEquals("TERMINAL.UNEXPECTED_FAILURE", FailureCode.UNEXPECTED_FAILURE.code());
        Set<String> codes = new HashSet<>();
        for (FailureCode reason : FailureCode.values()) {
            assertTrue(codes.add(reason.code()));
        }
    }
}
