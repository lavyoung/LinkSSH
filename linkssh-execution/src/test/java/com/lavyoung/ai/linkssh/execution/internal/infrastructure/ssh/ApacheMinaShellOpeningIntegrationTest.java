package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.command.Command;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * 用真实回环 SSH 协议验证 PTY 参数和父子通道关闭，不执行系统 Shell 或外部命令。
 *
 * <p>临时主机密钥和合成认证材料在运行时生成，客户端强制验证固定主机指纹。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class ApacheMinaShellOpeningIntegrationTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final char[] password = new char[24];
    private final SshSessionId sessionId = SshSessionId.newId();
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch destroyed = new CountDownLatch(1);
    private final AtomicReference<Map<String, String>> environment = new AtomicReference<>();
    private SshServer server;
    private ApacheMinaSshSessionAdapter adapter;

    @BeforeEach
    void startLoopbackServerAndAuthenticate() throws Exception {
        SecureRandom random = new SecureRandom();
        for (int index = 0; index < password.length; index++) {
            password[index] = (char) ('a' + random.nextInt(26));
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair hostKey = generator.generateKeyPair();
        server = SshServer.setUpDefaultServer();
        server.setIoServiceFactoryFactory(SshIoTransport.newFactory());
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(KeyPairProvider.wrap(hostKey));
        server.setPasswordAuthenticator((username, supplied, session) -> {
            char[] candidate = supplied.toCharArray();
            try {
                return "shell-test-user".equals(username) && Arrays.equals(password, candidate);
            } finally {
                Arrays.fill(candidate, '\0');
            }
        });
        Command command = mock(Command.class);
        doAnswer(invocation -> {
            Environment received = invocation.getArgument(1);
            environment.set(Map.copyOf(received.getEnv()));
            started.countDown();
            return null;
        }).when(command).start(any(), any());
        doAnswer(invocation -> {
            destroyed.countDown();
            return null;
        }).when(command).destroy(any());
        server.setShellFactory(session -> command);
        server.start();

        CredentialReference reference = new CredentialReference(UUID.randomUUID());
        adapter = new ApacheMinaSshSessionAdapter(requested -> reference.equals(requested)
            ? Optional.of(new PasswordCredentialMaterial(password)) : Optional.empty());
        adapter.start();
        SshConnectionTarget target = new SshConnectionTarget(HostId.newId(), "127.0.0.1", server.getPort(),
            "shell-test-user", reference,
            new SshHostKeyFingerprint(KeyUtils.getFingerPrint(BuiltinDigests.sha256, hostKey.getPublic())));
        assertInstanceOf(SshConnectionResult.Connected.class,
            adapter.connect(sessionId, target, TIMEOUT, TIMEOUT));
    }

    @AfterEach
    void closeResources() throws Exception {
        try {
            if (adapter != null) adapter.close();
        } finally {
            try {
                if (server != null) server.stop(true);
            } finally {
                Arrays.fill(password, '\0');
            }
        }
    }

    @Test
    void shouldSendRequestedPtyColumnsRowsAndTerminalTypeToRealServer() throws Exception {
        ChannelShell shell = adapter.openShell(sessionId, new SshTerminalSize(123, 37), TIMEOUT).orElseThrow();
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS), "Server did not start the test Shell");
            Map<String, String> received = environment.get();
            assertAll(
                () -> assertEquals("123", received.get(Environment.ENV_COLUMNS)),
                () -> assertEquals("37", received.get(Environment.ENV_LINES)),
                () -> assertEquals("xterm-256color", received.get(Environment.ENV_TERM))
            );
            assertTrue(shell.isOpen());
        } finally {
            shell.close(true).await(TIMEOUT);
        }
    }

    @Test
    void shouldCloseChildShellWhenParentConnectionIsDisconnected() throws Exception {
        ChannelShell shell = adapter.openShell(sessionId, new SshTerminalSize(100, 30), TIMEOUT).orElseThrow();
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            adapter.disconnect(sessionId, TIMEOUT);
            assertTrue(shell.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), TIMEOUT.toMillis())
                .contains(ClientChannelEvent.CLOSED), "Client child channel was not closed");
            assertTrue(destroyed.await(5, TimeUnit.SECONDS), "Server test Shell was not destroyed");
            assertTrue(adapter.findStatus(sessionId).isEmpty());
        } finally {
            shell.close(true).await(TIMEOUT);
        }
    }
}
