package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.OutputAck;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.Pong;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.Resize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证客户端终端控制消息的不变量与现有尺寸约束的复用。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalClientControlTest {

    @ParameterizedTest
    @ValueSource(longs = {0, 3, 9007199254740993L, Long.MAX_VALUE})
    void acknowledgementKeepsBytePositionsWithoutLosingPrecision(long offset) {
        assertEquals(offset, new OutputAck(offset).nextOffset());
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, Long.MIN_VALUE})
    void negativeAcknowledgementIsRejected(long offset) {
        assertThrows(IllegalArgumentException.class, () -> new OutputAck(offset));
    }

    @Test
    void resizeReusesTheExistingCharacterSizeContract() {
        SshTerminalSize size = new SshTerminalSize(120, 32);
        assertSame(size, new Resize(size).size());
        assertThrows(NullPointerException.class, () -> new Resize(null));
        assertEquals(new SshTerminalSize(1, 1), new Resize(new SshTerminalSize(1, 1)).size());
        assertEquals(SshTerminalSize.MAX_COLUMNS,
            new Resize(new SshTerminalSize(SshTerminalSize.MAX_COLUMNS, SshTerminalSize.MAX_ROWS)).size().columns());
        assertThrows(IllegalArgumentException.class, () -> new Resize(new SshTerminalSize(0, 32)));
        assertThrows(IllegalArgumentException.class,
            () -> new Resize(new SshTerminalSize(120, SshTerminalSize.MAX_ROWS + 1)));
    }

    @Test
    void pongPreservesTheCorrelationIdAndRejectsMissingIds() {
        UUID nonce = UUID.fromString("e5884b1c-630e-47bb-9a77-3ab73051f2e3");
        assertEquals(nonce, new Pong(nonce).nonce());
        assertThrows(NullPointerException.class, () -> new Pong(null));
    }
}
