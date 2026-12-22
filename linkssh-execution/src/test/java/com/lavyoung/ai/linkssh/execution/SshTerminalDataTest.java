package com.lavyoung.ai.linkssh.execution;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端字节块的独占副本、完整复制和使用后清理，不建立网络连接。
 */
class SshTerminalDataTest {

    @Test
    void shouldCopyOnlyValidBytesAndIsolateSourceAndDestination() {
        byte[] source = {9, 3, 0, (byte) 0x80, 8};
        byte[] target = {7, 7, 7, 7, 7};
        try (var block = SshTerminalData.copyOf(source, 1, 3)) {
            Arrays.fill(source, (byte) 0);
            assertEquals(3, block.copyTo(target, 1));
            assertArrayEquals(new byte[]{7, 3, 0, (byte) 0x80, 7}, target);
            Arrays.fill(target, (byte) 0);
            block.copyTo(target, 0);
            assertArrayEquals(new byte[]{3, 0, (byte) 0x80, 0, 0}, target);
        } finally {
            Arrays.fill(source, (byte) 0);
            Arrays.fill(target, (byte) 0);
        }
    }

    @Test
    void shouldRejectInsufficientDestinationWithoutPartialWrite() {
        try (var block = SshTerminalData.copyOf(new byte[]{1, 2, 3}, 0, 3)) {
            byte[] target = {7, 7, 7};
            assertThrows(IndexOutOfBoundsException.class, () -> block.copyTo(target, 1));
            assertArrayEquals(new byte[]{7, 7, 7}, target);
            assertThrows(IndexOutOfBoundsException.class, () -> block.copyTo(target, Integer.MAX_VALUE));
            assertArrayEquals(new byte[]{7, 7, 7}, target);
        }
    }

    @Test
    void shouldClearOwnedArrayAndInvalidateReadsAfterRepeatedClose() throws Exception {
        var block = SshTerminalData.copyOf(new byte[]{1, 2, 3}, 0, 3);
        var field = SshTerminalData.class.getDeclaredField("data");
        field.setAccessible(true);
        byte[] owned = (byte[]) field.get(block);
        block.close();
        block.close();
        assertArrayEquals(new byte[3], owned);
        assertNull(field.get(block));
        assertThrows(IllegalStateException.class, block::size);
        assertThrows(IllegalStateException.class, () -> block.copyTo(new byte[3], 0));
        assertEquals("SshTerminalData[redacted]", block.toString());
    }

    @Test
    void shouldRejectEmptyOversizedAndInvalidSourceRangesBeforeCopy() {
        assertThrows(NullPointerException.class, () -> SshTerminalData.copyOf(null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> SshTerminalData.copyOf(new byte[1], 0, 0));
        assertThrows(IllegalArgumentException.class, () -> SshTerminalData.copyOf(new byte[1], 0, -1));
        assertThrows(IllegalArgumentException.class,
            () -> SshTerminalData.copyOf(new byte[1], 0, SshTerminalData.MAX_BYTES + 1));
        assertThrows(IndexOutOfBoundsException.class, () -> SshTerminalData.copyOf(new byte[2], -1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> SshTerminalData.copyOf(new byte[2], 1, 2));
        assertThrows(IndexOutOfBoundsException.class,
            () -> SshTerminalData.copyOf(new byte[2], Integer.MAX_VALUE, 1));
        try (var maximum = SshTerminalData.copyOf(new byte[SshTerminalData.MAX_BYTES], 0, SshTerminalData.MAX_BYTES)) {
            assertEquals(SshTerminalData.MAX_BYTES, maximum.size());
        }
    }
}
