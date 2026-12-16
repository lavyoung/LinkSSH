package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshConnectionFailure;
import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.SshSessionStatus;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialResolverPort;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;
import org.apache.sshd.server.SshServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.UnsatisfiedDependencyException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 SSH 配置的 Profile、依赖和真实客户端及会话生命周期。
 *
 * <p>仅连接回环地址上的临时 SSH 服务器，运行时生成合成认证材料和主机密钥，
 * 强制验证预期指纹，不执行命令或读取个人配置。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SshSessionConfigurationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Test
    void shouldNotCreateSessionPortWithoutLocalWindowsProfile() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(SshSessionConfiguration.class);
            context.refresh();
            assertTrue(context.getBeansOfType(SshSessionPort.class).isEmpty());
            assertTrue(context.getBeansOfType(SshSessionManagement.class).isEmpty());
        }
    }

    @Test
    void shouldFailWhenActiveProfileHasNoCredentialResolver() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("local-windows");
            context.registerBean(HostManagement.class, () -> mock(HostManagement.class));
            context.register(SshSessionConfiguration.class);
            var failure = assertThrows(UnsatisfiedDependencyException.class, context::refresh);
            assertInstanceOf(NoSuchBeanDefinitionException.class, failure.getMostSpecificCause());
        }
    }

    @Test
    void shouldStopCreatedClientWhenHostFacadeDependencyIsMissing() {
        SshClient client = ApacheMinaSshClientFactory.create();
        try (var factory = mockStatic(ApacheMinaSshClientFactory.class);
             var context = new AnnotationConfigApplicationContext()) {
            factory.when(ApacheMinaSshClientFactory::create).thenReturn(client);
            context.getEnvironment().setActiveProfiles("local-windows");
            context.registerBean(SshCredentialResolverPort.class, () -> reference -> Optional.empty());
            context.register(SshSessionConfiguration.class);

            var failure = assertThrows(UnsatisfiedDependencyException.class, context::refresh);
            assertInstanceOf(NoSuchBeanDefinitionException.class, failure.getMostSpecificCause());
            assertFalse(client.isStarted());
        } finally {
            client.stop();
        }
    }

    @Test
    void shouldStartClientAndStopItBeforeDestroyingCredentialResolver() {
        SshClient client = ApacheMinaSshClientFactory.create();
        var resolver = new RecordingResolver(client);
        ApacheMinaSshSessionAdapter adapter;
        try (var factory = mockStatic(ApacheMinaSshClientFactory.class)) {
            factory.when(ApacheMinaSshClientFactory::create).thenReturn(client);
            try (var context = new AnnotationConfigApplicationContext()) {
                context.getEnvironment().setActiveProfiles("local-windows");
                context.registerBean(HostManagement.class, () -> mock(HostManagement.class));
                context.registerBean("testCredentialResolver", RecordingResolver.class, () -> resolver,
                    definition -> definition.setDestroyMethodName("close"));
                context.register(SshSessionConfiguration.class);
                context.refresh();
                adapter = context.getBean(ApacheMinaSshSessionAdapter.class);
                assertSame(adapter, context.getBean(SshSessionPort.class));
                assertTrue(client.isStarted());
                assertFalse(resolver.closed);
            }
            assertFalse(client.isStarted());
            assertTrue(resolver.closed);
            assertTrue(resolver.clientStoppedWhenClosed);
            assertThrows(IllegalStateException.class, adapter::start);
            assertDoesNotThrow(adapter::close);
        } finally {
            client.stop();
        }
    }

    @Test
    void shouldCloseAuthenticatedSessionWhenContextCloses() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var hostKey = generator.generateKeyPair();
        char[] password = new char[24];
        var random = new SecureRandom();
        for (int index = 0; index < password.length; index++) {
            password[index] = (char) ('a' + random.nextInt(26));
        }

        var executor = Executors.newScheduledThreadPool(2);
        SshServer server = SshServer.setUpDefaultServer();
        CountDownLatch remoteClosed = new CountDownLatch(1);
        AtomicReference<PasswordCredentialMaterial> loaded = new AtomicReference<>();
        try {
            server.setHost("127.0.0.1");
            server.setPort(0);
            server.setScheduledExecutorService(executor, false);
            server.setKeyPairProvider(KeyPairProvider.wrap(hostKey));
            server.setPasswordAuthenticator((username, supplied, session) -> {
                char[] candidate = supplied.toCharArray();
                try {
                    return "linkssh-test-user".equals(username) && Arrays.equals(password, candidate);
                } finally {
                    Arrays.fill(candidate, '\0');
                }
            });
            server.addSessionListener(new SessionListener() {
                @Override
                public void sessionClosed(Session session) {
                    remoteClosed.countDown();
                }
            });
            server.start();

            var reference = new CredentialReference(UUID.randomUUID());
            var target = new SshConnectionTarget(new HostId(UUID.randomUUID()), "127.0.0.1",
                server.getPort(), "linkssh-test-user", reference,
                new SshHostKeyFingerprint(KeyUtils.getFingerPrint(BuiltinDigests.sha256, hostKey.getPublic())));
            SshCredentialResolverPort resolver = requested -> {
                if (!reference.equals(requested)) {
                    return Optional.empty();
                }
                var material = new PasswordCredentialMaterial(password);
                loaded.set(material);
                return Optional.of(material);
            };
            SshSessionId sessionId = SshSessionId.newId();
            SshSessionPort sessions;
            SshSessionManagement management;
            try (var context = new AnnotationConfigApplicationContext()) {
                context.getEnvironment().setActiveProfiles("local-windows");
                var hosts = mock(HostManagement.class);
                when(hosts.findById(target.hostId())).thenReturn(Optional.of(new HostManagement.Details(
                    target.hostId(), "Loopback Host", target.hostname(), target.port(), target.username(),
                    target.credentialReference(), target.expectedHostKeyFingerprint()
                )));
                context.registerBean(HostManagement.class, () -> hosts);
                context.registerBean(SshCredentialResolverPort.class, () -> resolver);
                context.register(SshSessionConfiguration.class);
                context.refresh();
                sessions = context.getBean(SshSessionPort.class);
                management = context.getBean(SshSessionManagement.class);
                assertEquals(1, context.getBeansOfType(SshSessionManagement.class).size());
                assertInstanceOf(SshConnectionResult.Connected.class,
                    management.connect(new SshSessionManagement.ConnectCommand(
                        sessionId, target.hostId(), TIMEOUT, TIMEOUT
                    )).orElseThrow());
                assertEquals(Optional.of(SshSessionStatus.CONNECTED), management.findStatus(sessionId));
                assertNotNull(loaded.get());
                assertThrows(IllegalStateException.class, () -> loaded.get().copyPassword());
            }

            assertTrue(remoteClosed.await(5, TimeUnit.SECONDS), "Server did not observe session closure");
            assertTrue(sessions.findStatus(sessionId).isEmpty());
            var failed = assertInstanceOf(SshConnectionResult.Failed.class,
                sessions.connect(SshSessionId.newId(), target, TIMEOUT, TIMEOUT));
            assertEquals(SshConnectionFailure.CLIENT_UNAVAILABLE, failed.failure());
        } finally {
            try {
                if (server.isStarted()) {
                    server.stop(false);
                }
            } finally {
                executor.shutdownNow();
                Arrays.fill(password, '\0');
                if (loaded.get() != null) {
                    loaded.get().close();
                }
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    /** 记录依赖资源被销毁时，SSH 客户端是否已经停止。 */
    static final class RecordingResolver implements SshCredentialResolverPort, AutoCloseable {

        private final SshClient client;
        private boolean closed;
        private boolean clientStoppedWhenClosed;

        RecordingResolver(SshClient client) {
            this.client = client;
        }

        @Override
        public Optional<SshCredentialMaterial> resolve(CredentialReference reference) {
            return Optional.empty();
        }

        @Override
        public void close() {
            clientStoppedWhenClosed = !client.isStarted();
            closed = true;
        }
    }
}
