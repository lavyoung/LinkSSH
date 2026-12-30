package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.Signal;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 真实 MINA 公钥认证回环及生产终端通道；合成 Shell 只回显字节，不执行系统命令。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
public final class MinaTerminalLoopback implements SshTerminalManagement, AutoCloseable {
    private final SshServer server;
    private final SshClient client;
    private final ClientSession parent;
    private final UUID caller;
    private SshTerminalId id;
    private ApacheMinaTerminalChannel channel;
    private final AtomicReference<Environment> environment = new AtomicReference<>();
    private final CountDownLatch resized = new CountDownLatch(1);
    private final AtomicBoolean stopping = new AtomicBoolean();

    public MinaTerminalLoopback(UUID caller) throws Exception {
        this.caller = caller;
        KeyPairGenerator keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        KeyPair host = keys.generateKeyPair();
        KeyPair identity = keys.generateKeyPair();
        server = SshServer.setUpDefaultServer();
        server.setIoServiceFactoryFactory(SshIoTransport.newFactory());
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(KeyPairProvider.wrap(host));
        server.setPublickeyAuthenticator((username, key, session) -> identity.getPublic().equals(key));
        server.setShellFactory(session -> new Command() {
            private InputStream input;
            private OutputStream output;
            private Thread worker;

            @Override
            public void setInputStream(InputStream value) {
                input = value;
            }

            @Override
            public void setOutputStream(OutputStream value) {
                output = value;
            }

            @Override
            public void setErrorStream(OutputStream value) {
            }

            @Override
            public void setExitCallback(ExitCallback value) {
            }

            @Override
            public void start(ChannelSession session, Environment env) {
                environment.set(env);
                env.addSignalListener((changed, signal) -> resized.countDown(), Signal.WINCH);
                worker = Thread.ofVirtual().start(() -> {
                    byte[] bytes = new byte[1024];
                    try {
                        int count;
                        while ((count = input.read(bytes)) != -1) {
                            output.write(bytes, 0, count);
                            output.flush();
                            Arrays.fill(bytes, (byte) 0);
                        }
                    } catch (IOException failure) {
                        if (!stopping.get()) throw new UncheckedIOException(failure);
                    } finally {
                        Arrays.fill(bytes, (byte) 0);
                    }
                });
            }

            @Override
            public void destroy(ChannelSession session) throws Exception {
                stopping.set(true);
                input.close();
                if (worker != null) {
                    worker.interrupt();
                    worker.join(2000);
                }
            }
        });
        server.start();
        client = SshClient.setUpDefaultClient();
        client.setIoServiceFactoryFactory(SshIoTransport.newFactory());
        client.setServerKeyVerifier((session, address, key) -> host.getPublic().equals(key));
        client.start();
        parent = client.connect("loopback-test-user", "127.0.0.1", server.getPort()).verify(5000).getSession();
        parent.addPublicKeyIdentity(identity);
        parent.auth().verify(5000);
    }

    @Override
    public synchronized OpenResult open(OpenCommand command) {
        if (!caller.equals(command.callerSessionId())) return OpenRejection.SESSION_NOT_AVAILABLE;
        try {
            ChannelShell shell = parent.createShellChannel();
            shell.setPtyColumns(command.size().columns());
            shell.setPtyLines(command.size().rows());
            shell.open().verify(command.timeout());
            channel = new ApacheMinaTerminalChannel(shell, 65536, Duration.ofSeconds(2));
            channel.watchParent(parent, Duration.ofSeconds(2));
            id = SshTerminalId.newId();
            return new Opened(id, command.sessionId(), command.size());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private boolean owned(UUID user, SshTerminalId terminal) {
        return caller.equals(user) && terminal.equals(id);
    }

    @Override
    public WriteResult write(UUID user, SshTerminalId terminal, SshTerminalData data, Duration wait) throws InterruptedException {
        return owned(user, terminal) ? channel.write(data, wait) : WriteResult.TERMINAL_NOT_AVAILABLE;
    }

    @Override
    public ReadResult read(UUID user, SshTerminalId terminal, long offset, int max, Duration wait) throws InterruptedException {
        return owned(user, terminal) ? channel.read(offset, max, wait) : ReadState.TERMINAL_NOT_AVAILABLE;
    }

    @Override
    public ResizeResult resize(UUID user, SshTerminalId terminal, SshTerminalSize size, Duration wait) throws InterruptedException {
        return owned(user, terminal) ? channel.resize(size, wait) : ResizeResult.TERMINAL_NOT_AVAILABLE;
    }

    @Override
    public void close(UUID user, SshTerminalId terminal, Duration wait) throws InterruptedException {
        if (owned(user, terminal)) {
            stopping.set(true);
            channel.close(wait);
        }
    }

    public boolean resized() throws Exception {
        return resized.await(3, TimeUnit.SECONDS) && "120".equals(environment.get().getEnv().get("COLUMNS"))
            && "40".equals(environment.get().getEnv().get("LINES"));
    }

    @Override
    public void close() throws Exception {
        stopping.set(true);
        try {
            if (channel != null) channel.close(Duration.ofSeconds(2));
        } finally {
            try {
                parent.close();
                client.stop();
            } finally {
                server.stop(true);
            }
        }
    }
}
