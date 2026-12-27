package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamState.OPENING;
import static com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamState.WAITING_ATTACH;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证单次终端打开的归属、状态转换和绑定期限，所有时刻均使用可控的纳秒读数。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamTest {

    private final SshSessionId parent = SshSessionId.newId();
    private final Reservation reservation = new Reservation(UUID.randomUUID(), UUID.randomUUID(), parent);
    private final SshTerminalStream stream = new SshTerminalStream(reservation);
    private final Opened opened = openedFor(parent);

    @Test
    void missingReservationOrResultCannotStartWaiting() {
        assertThrows(NullPointerException.class, () -> new SshTerminalStream(null));
        assertThrows(NullPointerException.class, () -> stream.markOpened(null, 100, 10));
        assertStillOpening();
    }

    @Test
    void differentParentCannotClaimTheReservation() {
        Opened foreign = openedFor(SshSessionId.newId());
        assertThrows(IllegalArgumentException.class, () -> stream.markOpened(foreign, 100, 10));
        assertStillOpening();
        stream.markOpened(opened, 200, 10);
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertFalse(stream.isAttachExpired(209));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void nonPositiveBudgetCannotPublishTerminal(long timeoutNanos) {
        assertThrows(IllegalArgumentException.class, () -> stream.markOpened(opened, 100, timeoutNanos));
        assertStillOpening();
    }

    @ParameterizedTest
    @ValueSource(longs = {100, -5, Long.MAX_VALUE - 4})
    void expiresAtDeadlineWithoutChangingStateOrLosingTerminal(long start) {
        // 最后一组读数跨过 long 上界，仍按实际经过的纳秒数判断。
        stream.markOpened(opened, start, 10);
        assertFalse(stream.isAttachExpired(start));
        assertFalse(stream.isAttachExpired(start + 9));
        assertTrue(stream.isAttachExpired(start + 10));
        assertTrue(stream.isAttachExpired(start + 11));
        assertSame(reservation, stream.reservation());
        assertEquals(WAITING_ATTACH, stream.state());
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertEquals("SshTerminalStream[state=WAITING_ATTACH]", stream.toString());
    }

    @Test
    void repeatedOpeningCannotReplaceTerminalOrExtendDeadline() {
        stream.markOpened(opened, 100, 10);
        Opened another = openedFor(parent);
        assertThrows(IllegalStateException.class, () -> stream.markOpened(opened, 105, 100));
        assertThrows(IllegalStateException.class, () -> stream.markOpened(another, 109, 100));
        assertEquals(opened.terminalId(), stream.terminalId().orElseThrow());
        assertTrue(stream.isAttachExpired(110));
        assertEquals(WAITING_ATTACH, stream.state());
    }

    private void assertStillOpening() {
        assertSame(reservation, stream.reservation());
        assertEquals(OPENING, stream.state());
        assertTrue(stream.terminalId().isEmpty());
        assertFalse(stream.isAttachExpired(Long.MAX_VALUE));
    }

    private static Opened openedFor(SshSessionId sessionId) {
        return new Opened(SshTerminalId.newId(), sessionId, new SshTerminalSize(80, 24));
    }
}
