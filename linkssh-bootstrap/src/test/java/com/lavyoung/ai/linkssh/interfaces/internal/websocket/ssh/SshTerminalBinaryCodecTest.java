package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalBinaryCodec.Frame;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalBinaryCodec.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端二进制协议的共用样本、方向、长度、数值边界和正文所有权。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalBinaryCodecTest {

    private static final HexFormat HEX = HexFormat.of();
    private static final String FIRST_INPUT = "0101000000000000000000016c730d";

    @ParameterizedTest
    @MethodSource("vectors")
    void sharedVectorsDecodeAndEncodeExactly(Kind kind, long position, String bodyHex, String wireHex) {
        byte[] wire = HEX.parseHex(wireHex);
        byte[] body = HEX.parseHex(bodyHex);
        byte[] actual = new byte[body.length];
        try (Frame frame = SshTerminalBinaryCodec.decode(ByteBuffer.wrap(wire), kind)) {
            assertEquals(kind, frame.kind());
            assertEquals(position, frame.position());
            frame.data().copyTo(actual, 0);
            assertArrayEquals(body, actual);
            byte[] encoded = SshTerminalBinaryCodec.encode(kind, position, frame.data());
            try {
                assertArrayEquals(wire, encoded);
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        } finally {
            Arrays.fill(wire, (byte) 0);
            Arrays.fill(body, (byte) 0);
            Arrays.fill(actual, (byte) 0);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void decodeUsesOnlyTheActiveRegionWithoutChangingItsView(int storage) {
        byte[] wire = HEX.parseHex(FIRST_INPUT);
        ByteBuffer source = storage % 2 == 0
            ? ByteBuffer.allocate(wire.length + 7) : ByteBuffer.allocateDirect(wire.length + 7);
        source.position(3).put(wire).limit(3 + wire.length).position(3);
        if (storage >= 2) {
            source = source.asReadOnlyBuffer();
        }
        source.order(ByteOrder.LITTLE_ENDIAN).mark();
        try (Frame frame = SshTerminalBinaryCodec.decode(source, Kind.INPUT)) {
            assertEquals(1, frame.position());
            assertEquals(3, source.position());
            assertEquals(3 + wire.length, source.limit());
            assertEquals(ByteOrder.LITTLE_ENDIAN, source.order());
            source.reset();
            assertEquals(3, source.position());
        } finally {
            Arrays.fill(wire, (byte) 0);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 11, 12, 16397})
    void invalidMessageLengthIsRejectedBeforeParsing(int size) {
        assertThrows(IllegalArgumentException.class,
            () -> SshTerminalBinaryCodec.decode(ByteBuffer.allocate(size), Kind.INPUT));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void wrongVersionUnknownTypeAndEitherReservedByteAreRejected(int field) {
        byte[] wire = HEX.parseHex(FIRST_INPUT);
        wire[field] = (byte) 0xff;
        try {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> SshTerminalBinaryCodec.decode(ByteBuffer.wrap(wire), Kind.INPUT));
            assertFalse(failure.getMessage().contains("6c730d"));
        } finally {
            Arrays.fill(wire, (byte) 0);
        }
    }

    @Test
    void oppositeDirectionsAreRejected() {
        byte[] input = HEX.parseHex(FIRST_INPUT);
        byte[] output = HEX.parseHex("010200000000000000000000410d0a");
        try {
            assertThrows(IllegalArgumentException.class,
                () -> SshTerminalBinaryCodec.decode(ByteBuffer.wrap(input), Kind.OUTPUT));
            assertThrows(IllegalArgumentException.class,
                () -> SshTerminalBinaryCodec.decode(ByteBuffer.wrap(output), Kind.INPUT));
        } finally {
            Arrays.fill(input, (byte) 0);
            Arrays.fill(output, (byte) 0);
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void invalidInputPositionIsRejected(long position) {
        byte[] wire = HEX.parseHex(FIRST_INPUT);
        ByteBuffer.wrap(wire).putLong(4, position);
        byte[] body = new byte[]{3};
        try (SshTerminalData data = SshTerminalData.copyOf(body, 0, body.length)) {
            assertThrows(IllegalArgumentException.class,
                () -> SshTerminalBinaryCodec.decode(ByteBuffer.wrap(wire), Kind.INPUT));
            assertThrows(IllegalArgumentException.class,
                () -> SshTerminalBinaryCodec.encode(Kind.INPUT, position, data));
        } finally {
            Arrays.fill(wire, (byte) 0);
            Arrays.fill(body, (byte) 0);
        }
    }

    @Test
    void outputEndPositionCannotOverflowAndTheExactBoundaryIsAccepted() {
        byte[] body = new byte[]{65, 13, 10};
        try (SshTerminalData data = SshTerminalData.copyOf(body, 0, body.length)) {
            assertThrows(IllegalArgumentException.class,
                () -> SshTerminalBinaryCodec.encode(Kind.OUTPUT, -1, data));
            assertThrows(IllegalArgumentException.class,
                () -> SshTerminalBinaryCodec.encode(Kind.OUTPUT, Long.MAX_VALUE - 2, data));
            byte[] wire = SshTerminalBinaryCodec.encode(Kind.OUTPUT, Long.MAX_VALUE - 3, data);
            try (Frame frame = SshTerminalBinaryCodec.decode(ByteBuffer.wrap(wire), Kind.OUTPUT)) {
                assertEquals(Long.MAX_VALUE - 3, frame.position());
                ByteBuffer.wrap(wire).putLong(4, Long.MAX_VALUE);
                assertThrows(IllegalArgumentException.class,
                    () -> SshTerminalBinaryCodec.decode(ByteBuffer.wrap(wire), Kind.OUTPUT));
            } finally {
                Arrays.fill(wire, (byte) 0);
            }
        } finally {
            Arrays.fill(body, (byte) 0);
        }
    }

    @Test
    void fullBodyLimitCanBeEncodedAndDecoded() {
        byte[] body = new byte[SshTerminalData.MAX_BYTES];
        try (SshTerminalData data = SshTerminalData.copyOf(body, 0, body.length)) {
            byte[] wire = SshTerminalBinaryCodec.encode(Kind.OUTPUT, 0, data);
            try (Frame frame = SshTerminalBinaryCodec.decode(ByteBuffer.wrap(wire), Kind.OUTPUT)) {
                assertEquals(16396, wire.length);
                assertEquals(SshTerminalData.MAX_BYTES, frame.data().size());
            } finally {
                Arrays.fill(wire, (byte) 0);
            }
        }
    }

    @Test
    void encodingBorrowsTheDataAndDecodeOwnsAnIndependentCopy() {
        byte[] body = new byte[]{65, 0, 3};
        byte[] actual = new byte[body.length];
        try (SshTerminalData data = SshTerminalData.copyOf(body, 0, body.length)) {
            byte[] wire = SshTerminalBinaryCodec.encode(Kind.INPUT, 1, data);
            Frame frame = SshTerminalBinaryCodec.decode(ByteBuffer.wrap(wire), Kind.INPUT);
            try {
                assertEquals(body.length, data.size());
                Arrays.fill(wire, (byte) 0);
                data.close();
                frame.data().copyTo(actual, 0);
                assertArrayEquals(body, actual);
                assertEquals("SshTerminalBinaryFrame[redacted]", frame.toString());
            } finally {
                frame.close();
                frame.close();
                Arrays.fill(wire, (byte) 0);
            }
            assertThrows(IllegalStateException.class, () -> frame.data().size());
        } finally {
            Arrays.fill(body, (byte) 0);
            Arrays.fill(actual, (byte) 0);
        }
    }

    @Test
    void missingParametersAndClosedDataAreRejected() {
        byte[] wire = HEX.parseHex(FIRST_INPUT);
        try {
            assertThrows(NullPointerException.class, () -> SshTerminalBinaryCodec.decode(null, Kind.INPUT));
            assertThrows(NullPointerException.class,
                () -> SshTerminalBinaryCodec.decode(ByteBuffer.wrap(wire), null));
            assertThrows(NullPointerException.class, () -> SshTerminalBinaryCodec.encode(Kind.INPUT, 1, null));
            try (SshTerminalData data = SshTerminalData.copyOf(wire, 12, wire.length - 12)) {
                assertThrows(NullPointerException.class, () -> SshTerminalBinaryCodec.encode(null, 1, data));
                data.close();
                assertThrows(IllegalStateException.class,
                    () -> SshTerminalBinaryCodec.encode(Kind.INPUT, 1, data));
            }
        } finally {
            Arrays.fill(wire, (byte) 0);
        }
    }

    private static Stream<Arguments> vectors() {
        return Stream.of(
            Arguments.of(Kind.INPUT, 1L, "6c730d", FIRST_INPUT),
            Arguments.of(Kind.OUTPUT, 0L, "410d0a", "010200000000000000000000410d0a"),
            Arguments.of(Kind.OUTPUT, 9007199254740993L, "f09f9880", "010200000020000000000001f09f9880"),
            Arguments.of(Kind.INPUT, Long.MAX_VALUE, "03", "010100007fffffffffffffff03")
        );
    }
}
