package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.SshCredentialManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreFailure;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialResolverPort;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialStorePort;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.localstorage.OwnerOnlyFileAccess;
import com.sun.jna.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证本地凭据通用装配与平台选择分离，不访问个人凭据或真实系统密钥链。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class LocalCredentialConfigurationTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void shouldRemainInactiveOutsideDesktopLocalProfileWithoutLoadingNativeAdapters() {
        try (MockedConstruction<WindowsCredentialManagerKeyStore> nativeAdapters =
                 mockConstruction(WindowsCredentialManagerKeyStore.class);
             AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("server-test");
            context.register(LocalCredentialConfiguration.class, PlatformCredentialConfiguration.class);
            context.refresh();
            assertTrue(context.getBeansOfType(CredentialEncryptionKeyStore.class).isEmpty());
            assertTrue(context.getBeansOfType(SshCredentialStorePort.class).isEmpty());
            assertTrue(context.getBeansOfType(SshCredentialManagement.class).isEmpty());
            assertTrue(nativeAdapters.constructed().isEmpty());
        }
    }

    @Test
    void shouldComposeFileStoreAndFacadeWithAnInjectedPlatformPort() throws Exception {
        Path directory = OwnerOnlyFileAccess.createDirectory(temporaryDirectory.resolve("credentials"));
        CredentialEncryptionKeyStore keyStore = mock(CredentialEncryptionKeyStore.class);
        HostManagement hosts = mock(HostManagement.class);
        CredentialReference reference = new CredentialReference(UUID.randomUUID());
        try (MockedConstruction<WindowsCredentialManagerKeyStore> nativeAdapters =
                 mockConstruction(WindowsCredentialManagerKeyStore.class);
             AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("desktop-local");
            context.registerBean("linkSshCredentialDirectory", Path.class, () -> directory);
            context.registerBean(CredentialEncryptionKeyStore.class, () -> keyStore);
            context.registerBean(HostManagement.class, () -> hosts);
            context.register(LocalCredentialConfiguration.class);
            context.refresh();

            SshCredentialStorePort store = context.getBean(SshCredentialStorePort.class);
            assertInstanceOf(AesGcmCredentialFileStore.class, store);
            assertSame(store, context.getBean(SshCredentialResolverPort.class));
            assertEquals(1, context.getBeansOfType(SshCredentialStorePort.class).size());
            assertEquals(1, context.getBeansOfType(SshCredentialManagement.class).size());
            assertFalse(store.delete(reference));
            verify(keyStore).delete(reference);
            verifyNoInteractions(hosts);
            assertTrue(nativeAdapters.constructed().isEmpty());
        }
    }

    @Test
    void shouldRejectUnsupportedPlatformAtStartupWithoutConstructingWindowsAdapter() {
        try (MockedStatic<Platform> platform = mockStatic(Platform.class);
             MockedConstruction<WindowsCredentialManagerKeyStore> nativeAdapters =
                 mockConstruction(WindowsCredentialManagerKeyStore.class);
             AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            platform.when(Platform::isWindows).thenReturn(false);
            context.getEnvironment().setActiveProfiles("desktop-local");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                "credential-test", Map.of("linkssh.credentials.namespace", "com.lavyoung.ai.linkssh.test")));
            context.register(PlatformCredentialConfiguration.class, LocalCredentialConfiguration.class);

            BeanCreationException failure = assertThrows(BeanCreationException.class, context::refresh);
            CredentialStoreUnavailableException cause = assertInstanceOf(
                CredentialStoreUnavailableException.class, failure.getMostSpecificCause());
            assertEquals(CredentialStoreFailure.OPERATION_UNSUPPORTED, cause.reason());
            assertTrue(nativeAdapters.constructed().isEmpty());
        }
    }
}
