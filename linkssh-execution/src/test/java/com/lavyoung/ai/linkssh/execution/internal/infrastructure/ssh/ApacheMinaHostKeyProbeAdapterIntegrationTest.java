package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshHostKeyProbePort;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.UserAuth;
import org.apache.sshd.server.auth.UserAuthFactory;
import org.apache.sshd.server.auth.UserAuthNoneFactory;
import org.apache.sshd.server.session.ServerSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 使用回环 SSH 和静默 TCP 服务验证探测身份、禁止认证及等待上限。
 *
 * <p>主机密钥在内存中生成，不连接真实服务器或读取个人凭据。</p>
 */
@Timeout(15)
class ApacheMinaHostKeyProbeAdapterIntegrationTest {

    @Test
    void shouldObserveHostKeyWithoutStartingAuthenticationAndCloseConnection() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair key = generator.generateKeyPair();
        AtomicInteger authenticationRequests = new AtomicInteger();
        CountDownLatch connectionClosed = new CountDownLatch(1);
        try (SshServer server = SshServer.setUpDefaultServer()) {
            server.setIoServiceFactoryFactory(SshIoTransport.newFactory());
            server.setHost("127.0.0.1");
            server.setPort(0);
            server.setKeyPairProvider(KeyPairProvider.wrap(key));
            server.setUserAuthFactories(List.of(new UserAuthFactory() {
                @Override
                public String getName() {
                    return "none";
                }

                @Override
                public UserAuth createUserAuth(ServerSession session) throws IOException {
                    authenticationRequests.incrementAndGet();
                    return UserAuthNoneFactory.INSTANCE.createUserAuth(session);
                }
            }));
            server.addSessionListener(new SessionListener() {
                @Override
                public void sessionClosed(Session session) {
                    connectionClosed.countDown();
                }
            });
            server.start();
            SshEndpoint endpoint = endpoint(server.getPort());

            SshHostKeyProbePort.Observation observation = new ApacheMinaHostKeyProbeAdapter()
                    .probe(endpoint, Duration.ofSeconds(5));

            assertEquals(endpoint, observation.endpoint());
            assertEquals(KeyUtils.getKeyType(key.getPublic()), observation.keyAlgorithm());
            assertEquals(KeyUtils.getFingerPrint(BuiltinDigests.sha256, key.getPublic()),
                    observation.fingerprint().value());
            assertTrue(connectionClosed.await(3, TimeUnit.SECONDS));
            assertEquals(0, authenticationRequests.get(), "Even none authentication must not begin");
        }
    }

    @Test
    void shouldTimeoutAgainstSilentPeerWithinCallerBudgetAndCloseSocket() throws Exception {
        try (ServerSocket listener = listener();
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Socket> accepted = executor.submit(listener::accept);
            Future<SshHostKeyProbePort.Observation> probe = executor.submit(() ->
                    new ApacheMinaHostKeyProbeAdapter().probe(endpoint(listener.getLocalPort()),
                            Duration.ofMillis(200)));
            try (Socket peer = accepted.get(2, TimeUnit.SECONDS)) {
                // Independent watchdog: a broken unit conversion must fail rather than hang the suite.
                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> probe.get(2, TimeUnit.SECONDS));
                SshHostKeyProbePort.ProbeException cause = assertInstanceOf(
                        SshHostKeyProbePort.ProbeException.class, failure.getCause());
                assertEquals(SshHostKeyProbePort.Failure.TIMEOUT, cause.failure());
                assertInstanceOf(java.util.concurrent.TimeoutException.class, cause.getCause());
                assertPeerClosed(peer);
            } finally {
                probe.cancel(true);
                accepted.cancel(true);
            }
        }
    }

    @Test
    void shouldRejectExcessCapacityAndPropagateInterruption() throws Exception {
        ApacheMinaHostKeyProbeAdapter adapter = new ApacheMinaHostKeyProbeAdapter(1);
        try (ServerSocket listener = listener();
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Socket> accepted = executor.submit(listener::accept);
            CountDownLatch interrupted = new CountDownLatch(1);
            Future<?> probe = executor.submit(() -> {
                try {
                    adapter.probe(endpoint(listener.getLocalPort()), Duration.ofSeconds(10));
                    throw new AssertionError("Interrupted probe must not succeed");
                } catch (InterruptedException expected) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                }
            });
            try (Socket peer = accepted.get(2, TimeUnit.SECONDS)) {
                SshHostKeyProbePort.ProbeException rejected = assertThrows(
                        SshHostKeyProbePort.ProbeException.class,
                        () -> adapter.probe(endpoint(listener.getLocalPort()), Duration.ofSeconds(1)));
                assertEquals(SshHostKeyProbePort.Failure.CAPACITY_EXCEEDED, rejected.failure());
                probe.cancel(true);
                assertTrue(interrupted.await(3, TimeUnit.SECONDS));
                assertPeerClosed(peer);
            } finally {
                probe.cancel(true);
                accepted.cancel(true);
            }
        }
    }

    private static ServerSocket listener() throws IOException {
        return new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
    }

    private static void assertPeerClosed(Socket peer) throws IOException {
        peer.setSoTimeout(3000);
        try {
            // EOF and reset both demonstrate closure; a read timeout must still fail the test.
            peer.getInputStream().readAllBytes();
        } catch (SocketException reset) {
            // Interrupting an in-flight handshake may cause TCP reset instead of orderly EOF.
        }
    }

    private static SshEndpoint endpoint(int port) {
        return new SshEndpoint("127.0.0.1", port, "probe-test-user");
    }
}
