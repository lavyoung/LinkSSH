package com.lavyoung.ai.linkssh.session;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** 验证关闭帧、父通道断开及输入流所有权，不读取真实标准输入。 */
class LinkSshLocalApiShutdownInputTest {

    @Test
    void shouldReadFragmentedFrameWithoutReadingBeyondItOrClosingInput() throws Exception {
        var input = new RecordingInput(frame(), -1, null, true);

        assertEquals(LinkSshLocalApiShutdownInput.Reason.REQUESTED,
                LinkSshLocalApiShutdownInput.awaitShutdown(input));
        assertEquals(5, input.position);
        assertFalse(input.closed);
    }

    @Test
    void shouldLeaveFollowingBytesForTheirOwner() throws Exception {
        var input = new ByteArrayInputStream(new byte[] {0x4C, 0x53, 0x53, 0x44, 1, 7, 8, 9});

        assertEquals(LinkSshLocalApiShutdownInput.Reason.REQUESTED,
                LinkSshLocalApiShutdownInput.awaitShutdown(input));
        assertArrayEquals(new byte[] {7, 8, 9}, input.readAllBytes());
    }

    @Test
    void shouldRecognizeCleanEofAsParentDisconnection() throws Exception {
        var input = new RecordingInput(new byte[0], -1, null, false);

        assertEquals(LinkSshLocalApiShutdownInput.Reason.PARENT_DISCONNECTED,
                LinkSshLocalApiShutdownInput.awaitShutdown(input));
        assertFalse(input.closed);
    }

    @Test
    void shouldRejectEveryPartialFrameInsteadOfTreatingItAsCleanEof() {
        for (int length = 1; length < 5; length++) {
            var input = new RecordingInput(Arrays.copyOf(frame(), length), -1, null, false);
            assertThrows(EOFException.class, () -> LinkSshLocalApiShutdownInput.awaitShutdown(input));
            assertEquals(length, input.position);
            assertFalse(input.closed);
        }
    }

    @Test
    void shouldRejectUnknownMagicAndVersionWithoutScanningForAnotherFrame() {
        for (int index = 0; index < 5; index++) {
            byte[] data = Arrays.copyOf(frame(), 10);
            data[index] ^= 1;
            System.arraycopy(frame(), 0, data, 5, 5);
            var input = new RecordingInput(data, -1, null, false);

            assertThrows(IOException.class, () -> LinkSshLocalApiShutdownInput.awaitShutdown(input));
            assertEquals(5, input.position);
            assertFalse(input.closed);
        }
    }

    @Test
    void shouldPreserveOriginalIoFailureBeforeOrDuringFrame() {
        for (int failureAt = 0; failureAt < 5; failureAt++) {
            var failure = new IOException("synthetic controlled pipe failure");
            var input = new RecordingInput(frame(), failureAt, failure, false);

            assertSame(failure, assertThrows(IOException.class,
                    () -> LinkSshLocalApiShutdownInput.awaitShutdown(input)));
            assertEquals(failureAt, input.position);
            assertFalse(input.closed);
        }
    }

    @Test
    void shouldRejectNullInput() {
        assertThrows(NullPointerException.class, () -> LinkSshLocalApiShutdownInput.awaitShutdown(null));
    }

    private static byte[] frame() {
        return new byte[] {0x4C, 0x53, 0x53, 0x44, 1};
    }

    private static final class RecordingInput extends InputStream {
        private final byte[] data;
        private final int failureAt;
        private final IOException failure;
        private final boolean rejectReadPastFrame;
        private int position;
        private boolean closed;

        private RecordingInput(byte[] data, int failureAt, IOException failure, boolean rejectReadPastFrame) {
            this.data = data;
            this.failureAt = failureAt;
            this.failure = failure;
            this.rejectReadPastFrame = rejectReadPastFrame;
        }

        @Override
        public int read() throws IOException {
            if (failure != null && position == failureAt) throw failure;
            if (position == data.length) {
                if (rejectReadPastFrame) throw new AssertionError("Must not read past the shutdown frame");
                return -1;
            }
            return data[position++] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            int value = read();
            if (value == -1) return -1;
            buffer[offset] = (byte) value;
            return 1;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
