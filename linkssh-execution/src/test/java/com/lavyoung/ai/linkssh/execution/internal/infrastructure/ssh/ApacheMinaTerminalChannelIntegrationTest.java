package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.*;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialResolverPort;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import com.lavyoung.ai.linkssh.host.*;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.common.channel.ChannelPipedInputStream;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.Signal;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.DestructionAwareBeanPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 通过已认证且校验主机密钥的真实回环连接验证终端组合链路。
 *
 * <p>服务端只回显合成字节，不启动操作系统 Shell 或执行系统命令。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class ApacheMinaTerminalChannelIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final String TEST_USERNAME = "terminal-fixture";
    private static final String TEST_PASSWORD = "synthetic-terminal-fixture";
    private SshServer server;
    private ApacheMinaSshSessionAdapter sessions;
    private SshSessionId sessionId;
    private SshConnectionTarget target;
    private SshTerminalPort.Channel terminal;
    private final BlockingQueue<EchoShell> shells = new LinkedBlockingQueue<>();

    @BeforeEach
    void startAuthenticatedLoopback() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair hostKey = generator.generateKeyPair();
        server = SshServer.setUpDefaultServer();
        server.setIoServiceFactoryFactory(SshIoTransport.newFactory());
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(KeyPairProvider.wrap(hostKey));
        server.setPasswordAuthenticator((username, password, session) ->
            TEST_USERNAME.equals(username) && TEST_PASSWORD.equals(password));
        server.setShellFactory(channel -> {
            EchoShell shell = new EchoShell();
            shells.add(shell);
            return shell;
        });
        server.start();
        CredentialReference credential = new CredentialReference(UUID.randomUUID());
        sessions = new ApacheMinaSshSessionAdapter(reference -> credential.equals(reference)
            ? Optional.of(new PasswordCredentialMaterial(TEST_PASSWORD.toCharArray())) : Optional.empty());
        sessions.start();
        sessionId = SshSessionId.newId();
        target = new SshConnectionTarget(new HostId(UUID.randomUUID()),
            "127.0.0.1", server.getPort(), TEST_USERNAME, credential,
            new SshHostKeyFingerprint(KeyUtils.getFingerPrint(BuiltinDigests.sha256, hostKey.getPublic())));
        assertInstanceOf(SshConnectionResult.Connected.class, sessions.connect(sessionId, target, WAIT, WAIT));
    }

    @AfterEach
    void stopOwnedResources() throws Exception {
        try {
            if (terminal != null) terminal.close(WAIT);
        } finally {
            try {
                if (sessions != null) sessions.close();
            } finally {
                if (server != null && server.isStarted()) server.stop(true);
            }
        }
    }

    @Test
    void shouldCloseManagedTerminalBeforeDestroyingParentSessionAdapter() throws Exception {
        UUID caller = UUID.randomUUID();
        SshSessionId managedId = SshSessionId.newId();
        AtomicReference<EchoShell> managedShell = new AtomicReference<>();
        AtomicReference<SshSessionPort> managedPort = new AtomicReference<>();
        AtomicBoolean terminalReleasedBeforeParent = new AtomicBoolean();
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("desktop-local");
            DefaultConversionService conversions = new DefaultConversionService();
            conversions.addConverter(String.class, Duration.class, Duration::parse);
            context.getBeanFactory().setConversionService(conversions);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("managed-terminal", Map.of(
                "linkssh.ssh.max-sessions", "32", "linkssh.ssh.timeouts.close", "PT5S",
                "linkssh.ssh.terminal.max-terminals", "2", "linkssh.ssh.terminal.output-buffer-bytes", "128",
                "linkssh.ssh.terminal.timeouts.close", "PT5S")));
            HostManagement hosts = mock(HostManagement.class);
            when(hosts.prepareConnection(target.hostId())).thenReturn(Optional.of(new HostManagement.Ready(target)));
            context.registerBean(HostManagement.class, () -> hosts);
            context.registerBean(SshCredentialResolverPort.class, () -> reference ->
                Optional.of(new PasswordCredentialMaterial(TEST_PASSWORD.toCharArray())));
            context.getBeanFactory().addBeanPostProcessor(new DestructionAwareBeanPostProcessor() {
                @Override
                public void postProcessBeforeDestruction(Object bean, String beanName) {
                    if (!beanName.equals("sshSessionPort") || managedShell.get() == null) {
                        return;
                    }
                    try {
                        terminalReleasedBeforeParent.set(managedShell.get().destroyed.await(5, TimeUnit.SECONDS)
                            && managedPort.get().findStatus(managedId).equals(Optional.of(SshSessionStatus.CONNECTED)));
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            context.register(SshSessionConfiguration.class, SshTerminalConfiguration.class);
            context.refresh();
            SshSessionManagement management = context.getBean(SshSessionManagement.class);
            assertInstanceOf(SshConnectionResult.Connected.class, management.connect(
                new SshSessionManagement.ConnectCommand(caller, managedId, target.hostId(), WAIT, WAIT)).orElseThrow());
            managedPort.set(context.getBean(SshSessionPort.class));
            SshTerminalManagement terminals = context.getBean(SshTerminalManagement.class);
            assertInstanceOf(SshTerminalManagement.Opened.class, terminals.open(
                new SshTerminalManagement.OpenCommand(caller, managedId, new SshTerminalSize(80, 24), WAIT)));
            managedShell.set(awaitShell());
        }
        assertTrue(terminalReleasedBeforeParent.get(), "Terminal must release remote Shell while parent is still connected");
        assertTrue(managedPort.get().findStatus(managedId).isEmpty());
    }

    @Test
    void shouldRoundTripBytesResizeAndReuseParentAfterClosingOnlyTerminal() throws Exception {
        SshTerminalPort port = new ApacheMinaTerminalAdapter(sessions, 128, WAIT);
        assertTrue(port.open(SshSessionId.newId(), new SshTerminalSize(100, 30), WAIT).isEmpty());
        terminal = port.open(sessionId, new SshTerminalSize(100, 30), WAIT).orElseThrow();
        EchoShell shell = awaitShell();
        assertEquals("100", shell.environment.getEnv().get(Environment.ENV_COLUMNS));
        assertEquals("30", shell.environment.getEnv().get(Environment.ENV_LINES));
        byte[] synthetic = new byte[]{0, 1, 2, 13, 10, (byte) 0xff};
        try (SshTerminalData input = SshTerminalData.copyOf(synthetic, 0, synthetic.length)) {
            assertEquals(SshTerminalManagement.WriteResult.WRITTEN, terminal.write(input, WAIT));
            assertEquals(synthetic.length, input.size());
            assertBytes(terminal, synthetic);
        } finally {
            Arrays.fill(synthetic, (byte) 0);
        }
        assertEquals(SshTerminalManagement.ResizeResult.RESIZED,
            terminal.resize(new SshTerminalSize(132, 41), WAIT));
        assertTrue(shell.resized.await(5, TimeUnit.SECONDS));
        assertEquals("132", shell.environment.getEnv().get(Environment.ENV_COLUMNS));
        assertEquals("41", shell.environment.getEnv().get(Environment.ENV_LINES));
        terminal.close(WAIT);
        assertTrue(shell.destroyed.await(5, TimeUnit.SECONDS));
        assertNull(shell.failure.get());
        assertEquals(Optional.of(SshSessionStatus.CONNECTED), sessions.findStatus(sessionId));
        terminal = port.open(sessionId, new SshTerminalSize(80, 24), WAIT).orElseThrow();
        awaitShell();
    }

    @Test
    void shouldRetainFinalOutputUntilAcknowledgedAfterRemoteShellExits() throws Exception {
        ChannelShell raw = sessions.openShell(sessionId, new SshTerminalSize(80, 24), WAIT).orElseThrow();
        ApacheMinaTerminalChannel watched = new ApacheMinaTerminalChannel(raw, 128, WAIT);
        terminal = watched;
        watched.watchParent(raw.getClientSession(), WAIT);
        EchoShell shell = awaitShell();
        CountDownLatch closed = new CountDownLatch(1);
        raw.addCloseFutureListener(future -> closed.countDown());
        byte[] tail = new byte[]{7, 8, 9};
        shell.output.write(tail);
        shell.output.flush();
        shell.exit.onExit(0);
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        assertFalse(raw.isOpen());
        assertBytes(terminal, tail);
        assertEquals(SshTerminalManagement.ReadState.END_OF_STREAM, terminal.read(tail.length, 128, WAIT));
        Arrays.fill(tail, (byte) 0);
        assertEquals(Optional.of(SshSessionStatus.CONNECTED), sessions.findStatus(sessionId));
    }

    private EchoShell awaitShell() throws InterruptedException {
        EchoShell shell = shells.poll(5, TimeUnit.SECONDS);
        assertNotNull(shell, "Server did not receive the Shell request");
        assertTrue(shell.started.await(5, TimeUnit.SECONDS));
        return shell;
    }

    @Test
    void shouldAutomaticallyReleaseOutputAfterActualParentSessionDisconnects() throws Exception {
        ChannelShell raw = sessions.openShell(sessionId, new SshTerminalSize(80, 24), WAIT).orElseThrow();
        ChannelPipedInputStream source = assertInstanceOf(ChannelPipedInputStream.class, raw.getInvertedOut());
        ApacheMinaTerminalChannel watched = new ApacheMinaTerminalChannel(raw, 128, WAIT);
        terminal = watched;
        watched.watchParent(raw.getClientSession(), WAIT);
        EchoShell shell = awaitShell();
        assertTrue(source.isOpen());
        sessions.disconnect(sessionId, WAIT);
        assertTrue(shell.destroyed.await(5, TimeUnit.SECONDS));
        awaitOutputRelease(source);
        assertEquals(SshTerminalManagement.ReadState.TERMINAL_NOT_AVAILABLE, terminal.read(0, 128, WAIT));
        terminal.close(WAIT);
    }

    @Test
    void shouldReleaseOldTerminalOnReconnectWithoutClosingReplacementParent() throws Exception {
        ChannelShell raw = sessions.openShell(sessionId, new SshTerminalSize(80, 24), WAIT).orElseThrow();
        ChannelPipedInputStream source = assertInstanceOf(ChannelPipedInputStream.class, raw.getInvertedOut());
        ApacheMinaTerminalChannel old = new ApacheMinaTerminalChannel(raw, 128, WAIT);
        terminal = old;
        old.watchParent(raw.getClientSession(), WAIT);
        awaitShell();
        assertInstanceOf(SshConnectionResult.Connected.class, sessions.connect(sessionId, target, WAIT, WAIT));
        awaitOutputRelease(source);
        old.close(WAIT);
        assertEquals(Optional.of(SshSessionStatus.CONNECTED), sessions.findStatus(sessionId));
        terminal = new ApacheMinaTerminalAdapter(sessions, 128, WAIT)
            .open(sessionId, new SshTerminalSize(80, 24), WAIT).orElseThrow();
        awaitShell();
        byte[] synthetic = new byte[]{7, 6, 5};
        try (SshTerminalData input = SshTerminalData.copyOf(synthetic, 0, synthetic.length)) {
            assertEquals(SshTerminalManagement.WriteResult.WRITTEN, terminal.write(input, WAIT));
            assertBytes(terminal, synthetic);
        } finally {
            Arrays.fill(synthetic, (byte) 0);
        }
    }

    private static void awaitOutputRelease(ChannelPipedInputStream source) throws InterruptedException {
        long started = System.nanoTime();
        while (source.isOpen()) {
            if (System.nanoTime() - started >= WAIT.toNanos()) {
                fail("Disconnected parent did not release the client output stream");
            }
            Thread.sleep(1);
        }
    }

    @Test
    void shouldReleaseRemoteShellAfterInputFailureWithoutClosingParent() throws Exception {
        ChannelShell raw = sessions.openShell(sessionId, new SshTerminalSize(80, 24), WAIT).orElseThrow();
        terminal = new ApacheMinaTerminalChannel(raw, 128, WAIT);
        EchoShell shell = awaitShell();
        raw.getInvertedIn().close();
        try (SshTerminalData input = SshTerminalData.copyOf(new byte[]{1, 2}, 0, 2)) {
            assertThrows(UncheckedIOException.class, () -> terminal.write(input, WAIT));
        }
        assertTrue(shell.destroyed.await(5, TimeUnit.SECONDS));
        assertNull(shell.failure.get());
        assertEquals(Optional.of(SshSessionStatus.CONNECTED), sessions.findStatus(sessionId));
    }

    private static void assertBytes(SshTerminalPort.Channel terminal, byte[] expected) throws Exception {
        byte[] actual = new byte[expected.length];
        int received = 0;
        try {
            while (received < actual.length) {
                try (SshTerminalManagement.Output block = assertInstanceOf(SshTerminalManagement.Output.class,
                    terminal.read(received, actual.length - received, WAIT))) {
                    assertEquals(received, block.offset());
                    received += block.data().copyTo(actual, received);
                }
            }
            assertArrayEquals(expected, actual);
        } finally {
            Arrays.fill(actual, (byte) 0);
        }
    }

    /**
     * 实际 SSH 传输后的合成字节回显器，拥有且回收自己的读取线程。
     *
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    private static final class EchoShell implements Command {
        private InputStream input;
        private OutputStream output;
        private ExitCallback exit;
        private Environment environment;
        private Thread reader;
        private volatile boolean stopping;
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch resized = new CountDownLatch(1);
        private final CountDownLatch destroyed = new CountDownLatch(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        @Override
        public void setInputStream(InputStream input) {
            this.input = input;
        }

        @Override
        public void setOutputStream(OutputStream output) {
            this.output = output;
        }

        @Override
        public void setErrorStream(OutputStream error) {
            // 此回显器只使用普通输出，合成字节不写入诊断日志。
        }

        @Override
        public void setExitCallback(ExitCallback exit) {
            this.exit = exit;
        }

        @Override
        public void start(ChannelSession channel, Environment environment) {
            this.environment = environment;
            environment.addSignalListener((changed, signal) -> resized.countDown(), Signal.WINCH);
            reader = Thread.ofVirtual().name("terminal-fixture-echo").start(this::echo);
            started.countDown();
        }

        private void echo() {
            byte[] batch = new byte[64];
            try {
                int count;
                while ((count = input.read(batch)) >= 0) {
                    if (count > 0) {
                        output.write(batch, 0, count);
                        output.flush();
                        Arrays.fill(batch, (byte) 0);
                    }
                }
            } catch (IOException | RuntimeException problem) {
                if (!stopping) failure.compareAndSet(null, problem);
            } finally {
                Arrays.fill(batch, (byte) 0);
            }
        }

        @Override
        public void destroy(ChannelSession channel) throws Exception {
            stopping = true;
            try {
                input.close();
            } finally {
                if (reader != null) {
                    reader.interrupt();
                    if (!reader.join(WAIT)) {
                        failure.compareAndSet(null, new IOException("Synthetic echo task did not stop"));
                    }
                }
                destroyed.countDown();
            }
        }
    }
}
