package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.SshCredentialManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialResolverPort;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialStorePort;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.localstorage.ExclusiveDirectoryLock;
import com.lavyoung.ai.linkssh.localstorage.OwnerOnlyFileAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 Execution 配置将真实 Windows 密钥链与加密文件组合为同一存储 Bean。
 *
 * <p>目录及锁由测试按 Bootstrap 输入契约提供，不导入 Bootstrap 或其他模块
 * internal 类型。仅使用空的合成密码、临时目录和随机测试命名空间。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 * @since 0.1.0
 */
@EnabledOnOs(OS.WINDOWS)
class WindowsCredentialConfigurationIntegrationTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void shouldRestoreCredentialAfterContextRecreationAndDeleteBothResources() throws Exception {
        String namespace = "com.lavyoung.ai.linkssh.test." + UUID.randomUUID();
        CredentialReference reference = new CredentialReference(UUID.randomUUID());
        Path directory = OwnerOnlyFileAccess.createDirectory(temporaryDirectory.resolve("credentials"));
        Path encryptedFile = directory.resolve(reference.value() + ".cred");
        WindowsCredentialManagerKeyStore cleanupKeys = new WindowsCredentialManagerKeyStore(namespace);

        try {
            try (ExclusiveDirectoryLock lock = ExclusiveDirectoryLock.acquire(directory);
                 AnnotationConfigApplicationContext context = context(lock.directory(), namespace)) {
                SshCredentialStorePort store = context.getBean(SshCredentialStorePort.class);
                assertInstanceOf(WindowsCredentialManagerKeyStore.class,
                    context.getBean(CredentialEncryptionKeyStore.class));
                assertSame(store, context.getBean(SshCredentialResolverPort.class));
                assertEquals(1, context.getBeansOfType(SshCredentialStorePort.class).size());
                assertEquals(1, context.getBeansOfType(SshCredentialManagement.class).size());
                try (PasswordCredentialMaterial material = new PasswordCredentialMaterial(new char[0])) {
                    store.store(reference, material);
                }
                assertTrue(Files.isRegularFile(encryptedFile));
                byte[] key = cleanupKeys.find(reference).orElseThrow();
                try {
                    assertEquals(32, key.length);
                } finally {
                    Arrays.fill(key, (byte) 0);
                }
            }

            // 新容器、新适配器与重新取得的目录锁共同验证持久资源可再次装配。
            try (ExclusiveDirectoryLock lock = ExclusiveDirectoryLock.acquire(directory);
                 AnnotationConfigApplicationContext context = context(lock.directory(), namespace)) {
                SshCredentialStorePort store = context.getBean(SshCredentialStorePort.class);
                try (SshCredentialMaterial restored = store.resolve(reference).orElseThrow()) {
                    assertTrue(restored instanceof PasswordCredentialMaterial);
                    char[] actual = ((PasswordCredentialMaterial) restored).copyPassword();
                    try {
                        assertArrayEquals(new char[0], actual);
                    } finally {
                        Arrays.fill(actual, '\0');
                    }
                }
                assertTrue(store.delete(reference));
                assertFalse(store.delete(reference));
                assertTrue(store.resolve(reference).isEmpty());
                assertFalse(Files.exists(encryptedFile));
                assertTrue(cleanupKeys.find(reference).isEmpty());
            }
        } finally {
            try {
                Files.deleteIfExists(encryptedFile);
            } finally {
                cleanupKeys.delete(reference);
            }
        }
    }

    private AnnotationConfigApplicationContext context(Path directory, String namespace) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        try {
            context.getEnvironment().setActiveProfiles("desktop-local");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                "test-credential-properties", Map.of("linkssh.credentials.namespace", namespace)
            ));
            context.registerBean("linkSshCredentialDirectory", Path.class, () -> directory);
            context.registerBean(HostManagement.class, () -> org.mockito.Mockito.mock(HostManagement.class));
            context.register(LocalCredentialConfiguration.class, PlatformCredentialConfiguration.class);
            context.refresh();
            return context;
        } catch (RuntimeException | Error failure) {
            try {
                context.close();
            } catch (RuntimeException | Error closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }
}
