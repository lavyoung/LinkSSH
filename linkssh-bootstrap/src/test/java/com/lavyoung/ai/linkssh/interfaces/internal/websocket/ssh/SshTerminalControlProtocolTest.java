package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端控制消息收发共用的字节上限和严格 UTF-8 文本边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalControlProtocolTest {

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"x\":\"中文\"}", "{\"x\":\"😀\"}"})
    void acceptsEncodableTextWithinTheProtocolLimit(String text) {
        assertDoesNotThrow(() -> SshTerminalControlProtocol.requireMessageText(text));
    }

    @Test
    void asciiBoundaryIsExactly4096Bytes() {
        assertEquals(4096, SshTerminalControlProtocol.MAX_MESSAGE_BYTES);
        assertDoesNotThrow(() -> SshTerminalControlProtocol.requireMessageText("a".repeat(4096)));
        assertThrows(IllegalArgumentException.class,
            () -> SshTerminalControlProtocol.requireMessageText("a".repeat(4097)));
    }

    @Test
    void multibyteCharactersAreCountedByUtf8Bytes() {
        assertDoesNotThrow(() -> SshTerminalControlProtocol.requireMessageText("中".repeat(1365) + "a"));
        assertThrows(IllegalArgumentException.class,
            () -> SshTerminalControlProtocol.requireMessageText("中".repeat(1366)));
        assertDoesNotThrow(() -> SshTerminalControlProtocol.requireMessageText("😀".repeat(1024)));
        assertThrows(IllegalArgumentException.class,
            () -> SshTerminalControlProtocol.requireMessageText("😀".repeat(1024) + "a"));
    }

    @Test
    void missingEmptyAndUnpairedSurrogatesAreRejected() {
        assertThrows(NullPointerException.class, () -> SshTerminalControlProtocol.requireMessageText(null));
        assertThrows(IllegalArgumentException.class, () -> SshTerminalControlProtocol.requireMessageText(""));
        for (char invalid : new char[]{(char) 0xd800, (char) 0xdc00}) {
            assertThrows(IllegalArgumentException.class,
                () -> SshTerminalControlProtocol.requireMessageText("x" + invalid));
        }
    }
}
