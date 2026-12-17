package com.lavyoung.ai.linkssh.session;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** 验证固定启动帧的格式、流所有权和临时令牌清理，不读取标准输入。 */
class LinkSshLocalApiSessionInputTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T08:00:00Z"), ZoneOffset.UTC);
    private static final Duration LIFETIME = Duration.ofMinutes(5);

    @Test
    void shouldReadFragmentedFrameWithoutClosingOrReadingPastItAndClearTemporaryToken() throws Exception {
        byte[] frame = frame();
        byte[] token = Arrays.copyOfRange(frame, 5, 37);
        var input = new RecordingInput(frame, frame.length, null);
        try (var session = LinkSshLocalApiSessionInput.read(input, LIFETIME, CLOCK)) {
            assertTrue(session.authenticate(token).isPresent());
            assertEquals(37, input.position);
            assertFalse(input.closed);
            assertNotNull(input.payloadBuffer);
            assertArrayEquals(new byte[32], input.payloadBuffer);
            // The input source remains its owner's data; only the parser's temporary array is cleared.
            assertArrayEquals(token, Arrays.copyOfRange(frame, 5, 37));
        } finally {
            Arrays.fill(token, (byte) 0);
            Arrays.fill(frame, (byte) 0);
        }
    }

    @Test
    void shouldRejectEveryTruncatedFrameAndClearAnyPartialToken() {
        byte[] complete = frame();
        try {
            for (int length = 0; length < 37; length++) {
                byte[] truncated = Arrays.copyOf(complete, length);
                var input = new RecordingInput(truncated, truncated.length, null);
                try {
                    var failure = assertThrows(EOFException.class,
                            () -> LinkSshLocalApiSessionInput.read(input, LIFETIME, CLOCK));
                    assertEquals("Local API session frame is incomplete", failure.getMessage());
                    assertInstanceOf(EOFException.class, failure.getCause());
                    assertFalse(input.closed);
                    if (input.payloadBuffer != null) {
                        assertArrayEquals(new byte[32], input.payloadBuffer);
                    }
                } finally {
                    Arrays.fill(truncated, (byte) 0);
                }
            }
        } finally {
            Arrays.fill(complete, (byte) 0);
        }
    }

    @Test
    void shouldRejectUnknownMagicAndVersionBeforeReadingToken() {
        for (int changedIndex : new int[] {0, 1, 2, 3, 4}) {
            byte[] frame = frame();
            frame[changedIndex] ^= 1;
            var input = new RecordingInput(frame, frame.length, null);
            try {
                assertThrows(IOException.class, () -> LinkSshLocalApiSessionInput.read(input, LIFETIME, CLOCK));
                assertNull(input.payloadBuffer);
                assertEquals(changedIndex < 4 ? 4 : 5, input.position);
                assertFalse(input.closed);
            } finally {
                Arrays.fill(frame, (byte) 0);
            }
        }
    }

    @Test
    void shouldPreserveIoFailureAndClearTokenReadBeforeFailure() {
        byte[] frame = frame();
        var raw = new IOException("synthetic pipe failure");
        var input = new RecordingInput(frame, 14, raw);
        try {
            assertSame(raw, assertThrows(IOException.class,
                    () -> LinkSshLocalApiSessionInput.read(input, LIFETIME, CLOCK)));
            assertEquals(14, input.position);
            assertNotNull(input.payloadBuffer);
            assertArrayEquals(new byte[32], input.payloadBuffer);
            assertFalse(input.closed);
        } finally {
            Arrays.fill(frame, (byte) 0);
        }
    }

    @Test
    void shouldClearReadTokenWhenSessionConstructionRejectsLifetime() {
        byte[] frame = frame();
        var input = new RecordingInput(frame, frame.length, null);
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> LinkSshLocalApiSessionInput.read(input, Duration.ZERO, CLOCK));
            assertNotNull(input.payloadBuffer);
            assertArrayEquals(new byte[32], input.payloadBuffer);
            assertFalse(input.closed);
        } finally {
            Arrays.fill(frame, (byte) 0);
        }
    }

    @Test
    void shouldRejectMissingArgumentsWithoutConsumingInput() {
        var input = new ByteArrayInputStream(new byte[0]);
        assertThrows(NullPointerException.class, () -> LinkSshLocalApiSessionInput.read(null, LIFETIME, CLOCK));
        assertThrows(NullPointerException.class, () -> LinkSshLocalApiSessionInput.read(input, null, CLOCK));
        assertThrows(NullPointerException.class, () -> LinkSshLocalApiSessionInput.read(input, LIFETIME, null));
    }

    private static byte[] frame() {
        byte[] frame = new byte[37];
        frame[0] = 0x4C;
        frame[1] = 0x53;
        frame[2] = 0x41;
        frame[3] = 0x53;
        frame[4] = 1;
        for (int index = 5; index < frame.length; index++) {
            frame[index] = (byte) index; // Synthetic fixture, never a production token.
        }
        return frame;
    }

    /** Keeps the parser's actual destination array so cleanup can be asserted after return. */
    private static final class RecordingInput extends InputStream {
        private final byte[] frame;
        private final int failureAt;
        private final IOException failure;
        private int position;
        private boolean closed;
        private byte[] payloadBuffer;

        private RecordingInput(byte[] frame, int failureAt, IOException failure) {
            this.frame = frame;
            this.failureAt = failureAt;
            this.failure = failure;
        }

        @Override
        public int read() throws IOException {
            if (failure != null && position >= failureAt) {
                throw failure;
            }
            if (position == frame.length) {
                if (frame.length < 37) {
                    return -1;
                }
                throw new AssertionError("Parser must not read beyond a complete frame");
            }
            return frame[position++] & 0xFF;
        }

        @Override
        public int read(byte[] destination, int offset, int length) throws IOException {
            if (position >= 5 && destination.length == 32) {
                payloadBuffer = destination;
            }
            if (failure != null && position >= failureAt) {
                throw failure;
            }
            if (position == frame.length) {
                return -1;
            }
            int count = Math.min(Math.min(length, 3), frame.length - position);
            if (failure != null) {
                count = Math.min(count, failureAt - position);
            }
            System.arraycopy(frame, position, destination, offset, count);
            position += count;
            return count;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
