package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialResolverPort;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshHostKeyProbePort;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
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
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.UnsatisfiedDependencyException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证首次信任 Bean 的启用条件、单例及真实回环探测，不读取平台凭据。
 */
@Timeout(15)
class SshHostKeyConfigurationTest {

    @Test
    void shouldRemainDisabledWithoutLocalWindowsProfile() {
        try (var context = new AnnotationConfigApplicationContext(SshHostKeyConfiguration.class)) {
            assertTrue(context.getBeansOfType(SshHostKeyProbePort.class).isEmpty());
            assertTrue(context.getBeansOfType(SshHostKeyManagement.class).isEmpty());
        }
    }

    @Test
    void shouldFailAtStartupWithoutHostManagement() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("local-windows");
            context.register(SshHostKeyConfiguration.class);
            var failure = assertThrows(UnsatisfiedDependencyException.class, context::refresh);
            assertInstanceOf(NoSuchBeanDefinitionException.class, failure.getMostSpecificCause());
        }
    }

    @Test
    void shouldCreateSingleInstancesWithoutReadingHostsOrCredentials() {
        var hosts = mock(HostManagement.class);
        try (var context = context(hosts)) {
            assertEquals(1, context.getBeansOfType(SshHostKeyProbePort.class).size());
            assertEquals(1, context.getBeansOfType(SshHostKeyManagement.class).size());
            assertSame(context.getBean(SshHostKeyProbePort.class), context.getBean("sshHostKeyProbePort"));
            assertSame(context.getBean(SshHostKeyManagement.class), context.getBean("sshHostKeyManagement"));
            assertTrue(context.getBeansOfType(SshCredentialResolverPort.class).isEmpty());
            assertInstanceOf(ApacheMinaHostKeyProbeAdapter.class, context.getBean(SshHostKeyProbePort.class));
            verifyNoInteractions(hosts);
        }
    }

    @Test
    void shouldProbeRealHostKeyWithoutAuthenticationAndConfirmAcrossBeanLookups() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var key = generator.generateKeyPair();
        var requests = new AtomicInteger();
        var remoteClosed = new CountDownLatch(1);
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
                    requests.incrementAndGet();
                    return UserAuthNoneFactory.INSTANCE.createUserAuth(session);
                }
            }));
            server.addSessionListener(new SessionListener() {
                @Override
                public void sessionClosed(Session session) {
                    remoteClosed.countDown();
                }
            });
            server.start();
            var hostId = HostId.newId();
            var endpoint = new SshEndpoint("127.0.0.1", server.getPort(), "test-user");
            var caller = UUID.randomUUID();
            var hosts = mock(HostManagement.class);
            when(hosts.findById(hostId)).thenReturn(Optional.of(
                    new HostManagement.Details(hostId, "Loopback", endpoint, false, false)));
            when(hosts.confirmHostKey(any())).thenReturn(HostManagement.HostKeyConfirmationResult.CONFIRMED);
            try (var context = context(hosts)) {
                var challenge = assertInstanceOf(SshHostKeyManagement.Challenge.class,
                        context.getBean(SshHostKeyManagement.class).probe(new SshHostKeyManagement.ProbeCommand(
                                caller, hostId, Duration.ofSeconds(5))));
                assertEquals(KeyUtils.getKeyType(key.getPublic()), challenge.keyAlgorithm());
                assertEquals(KeyUtils.getFingerPrint(BuiltinDigests.sha256, key.getPublic()),
                        challenge.fingerprint().value());
                assertEquals(endpoint, challenge.endpoint());
                assertTrue(remoteClosed.await(3, TimeUnit.SECONDS));
                assertEquals(0, requests.get());
                verify(hosts, never()).confirmHostKey(any());

                var command = new SshHostKeyManagement.ConfirmCommand(caller, hostId, challenge.confirmationId());
                assertEquals(SshHostKeyManagement.ConfirmationResult.CONFIRMED,
                        context.getBean("sshHostKeyManagement", SshHostKeyManagement.class).confirm(command));
                assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION,
                        context.getBean(SshHostKeyManagement.class).confirm(command));
                verify(hosts, times(1)).confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
                        hostId, endpoint, challenge.keyAlgorithm(), challenge.fingerprint()));
            }
        }
    }

    @Test
    void shouldInvalidatePreviousContextConfirmationAfterContainerRecreation() throws Exception {
        var hosts = mock(HostManagement.class);
        var port = mock(SshHostKeyProbePort.class);
        var hostId = HostId.newId();
        var caller = UUID.randomUUID();
        var endpoint = new SshEndpoint("host.invalid", 22, "test-user");
        var fingerprint = new com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
        when(hosts.findById(hostId)).thenReturn(Optional.of(
                new HostManagement.Details(hostId, "Test", endpoint, false, false)));
        when(port.probe(any(), any())).thenReturn(new SshHostKeyProbePort.Observation(endpoint, "ssh-ed25519", fingerprint));
        SshHostKeyManagement.Challenge challenge;
        // Replace only the transport for this state-lifetime test; the preceding test uses real MINA.
        try (var context = mockedTransportContext(hosts, port)) {
            challenge = assertInstanceOf(SshHostKeyManagement.Challenge.class,
                    context.getBean(SshHostKeyManagement.class).probe(new SshHostKeyManagement.ProbeCommand(
                            caller, hostId, Duration.ofSeconds(1))));
        }
        try (var context = mockedTransportContext(hosts, port)) {
            assertEquals(SshHostKeyManagement.ConfirmationResult.INVALID_CONFIRMATION,
                    context.getBean(SshHostKeyManagement.class).confirm(new SshHostKeyManagement.ConfirmCommand(
                            caller, hostId, challenge.confirmationId())));
            verify(hosts, never()).confirmHostKey(any());
        }
    }

    private static AnnotationConfigApplicationContext context(HostManagement hosts) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("local-windows");
        context.registerBean(HostManagement.class, () -> hosts);
        context.register(SshHostKeyConfiguration.class);
        try {
            context.refresh();
            return context;
        } catch (RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
    }

    private static AnnotationConfigApplicationContext mockedTransportContext(
            HostManagement hosts, SshHostKeyProbePort port) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("local-windows");
        context.registerBean(HostManagement.class, () -> hosts);
        context.registerBean("testProbePort", SshHostKeyProbePort.class, () -> port,
                definition -> definition.setPrimary(true));
        context.register(SshHostKeyConfiguration.class);
        try {
            context.refresh();
            return context;
        } catch (RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
    }
}
