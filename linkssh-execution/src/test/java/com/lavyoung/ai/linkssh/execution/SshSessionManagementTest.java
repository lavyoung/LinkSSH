package com.lavyoung.ai.linkssh.execution;

import com.lavyoung.ai.linkssh.host.HostId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证公开连接命令的身份完整性和正数超时约束。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SshSessionManagementTest {

    private final UUID caller = UUID.randomUUID();

    @Test
    void shouldRetainDistinctHostAndSessionIdentityAndTimeouts() {
        var sessionId = SshSessionId.newId();
        var hostId = HostId.newId();
        var command = new SshSessionManagement.ConnectCommand(
                caller, sessionId, hostId, Duration.ofSeconds(4), Duration.ofSeconds(7)
        );
        assertEquals(caller, command.callerSessionId());
        assertEquals(sessionId, command.sessionId());
        assertEquals(hostId, command.hostId());
        assertEquals(Duration.ofSeconds(4), command.connectTimeout());
        assertEquals(Duration.ofSeconds(7), command.authenticationTimeout());
    }

    @Test
    void shouldRejectEachMissingCommandParameter() {
        var sessionId = SshSessionId.newId();
        var hostId = HostId.newId();
        var timeout = Duration.ofSeconds(5);
        assertThrows(NullPointerException.class,
                () -> new SshSessionManagement.ConnectCommand(null, sessionId, hostId, timeout, timeout));
        assertThrows(NullPointerException.class,
                () -> new SshSessionManagement.ConnectCommand(caller, null, hostId, timeout, timeout));
        assertThrows(NullPointerException.class,
                () -> new SshSessionManagement.ConnectCommand(caller, sessionId, null, timeout, timeout));
        assertThrows(NullPointerException.class,
                () -> new SshSessionManagement.ConnectCommand(caller, sessionId, hostId, null, timeout));
        assertThrows(NullPointerException.class,
                () -> new SshSessionManagement.ConnectCommand(caller, sessionId, hostId, timeout, null));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void shouldRejectNonPositiveNetworkAndAuthenticationTimeouts(long seconds) {
        var sessionId = SshSessionId.newId();
        var hostId = HostId.newId();
        var invalid = Duration.ofSeconds(seconds);
        var valid = Duration.ofSeconds(5);
        assertThrows(IllegalArgumentException.class,
                () -> new SshSessionManagement.ConnectCommand(caller, sessionId, hostId, invalid, valid));
        assertThrows(IllegalArgumentException.class,
                () -> new SshSessionManagement.ConnectCommand(caller, sessionId, hostId, valid, invalid));
    }
}
