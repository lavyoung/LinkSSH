package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.*;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialResolverPort;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.host.*;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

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

    private final UUID caller = UUID.randomUUID();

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
            configureSessionProperties(context);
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
            configureSessionProperties(context);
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
                configureSessionProperties(context);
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
            server.setIoServiceFactoryFactory(SshIoTransport.newFactory());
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
                configureSessionProperties(context);
                var hosts = mock(HostManagement.class);
                when(hosts.prepareConnection(target.hostId())).thenReturn(Optional.of(new HostManagement.Ready(target)));
                context.registerBean(HostManagement.class, () -> hosts);
                context.registerBean(SshCredentialResolverPort.class, () -> resolver);
                context.register(SshSessionConfiguration.class);
                context.refresh();
                sessions = context.getBean(SshSessionPort.class);
                management = context.getBean(SshSessionManagement.class);
                assertEquals(1, context.getBeansOfType(SshSessionManagement.class).size());
                assertInstanceOf(SshConnectionResult.Connected.class,
                    management.connect(new SshSessionManagement.ConnectCommand(
                        caller, sessionId, target.hostId(), TIMEOUT, TIMEOUT
                    )).orElseThrow());
                assertEquals(Optional.of(SshSessionStatus.CONNECTED), management.findStatus(caller, sessionId));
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

    /**
     * 普通 Spring 隔离容器显式提供 ISO Duration 转换，真实 5s 由 Bootstrap 测试验证。
     */
    private static void configureSessionProperties(AnnotationConfigApplicationContext context) {
        context.getEnvironment().setActiveProfiles("local-windows");
        var conversions = new org.springframework.core.convert.support.DefaultConversionService();
        conversions.addConverter(String.class, Duration.class, Duration::parse);
        context.getBeanFactory().setConversionService(conversions);
        context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
            "session-test", java.util.Map.of("linkssh.ssh.max-sessions", "32",
            "linkssh.ssh.timeouts.close", "PT5S")));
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
