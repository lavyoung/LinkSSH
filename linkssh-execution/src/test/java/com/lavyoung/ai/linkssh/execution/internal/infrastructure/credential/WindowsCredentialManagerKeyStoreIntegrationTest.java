package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 使用随机测试命名空间验证真实 Windows 密钥链，结束时只清理本次条目。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@EnabledOnOs(OS.WINDOWS)
class WindowsCredentialManagerKeyStoreIntegrationTest {

    private final String namespace = "com.lavyoung.ai.linkssh.test." + UUID.randomUUID();
    private final CredentialReference reference = new CredentialReference(UUID.randomUUID());
    private final WindowsCredentialManagerKeyStore store = new WindowsCredentialManagerKeyStore(namespace);
    private final byte[] key = new byte[32];

    WindowsCredentialManagerKeyStoreIntegrationTest() {
        new SecureRandom().nextBytes(key);
    }

    @AfterEach
    void removeTestEntryAndClearKey() {
        try {
            store.delete(reference);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    @Test
    void shouldRoundTripIndependentCopiesAndDeleteIdempotently() {
        assertTrue(store.find(reference).isEmpty());
        assertFalse(store.delete(reference));
        store.create(reference, key);
        byte[] first = store.find(reference).orElseThrow();
        byte[] second = store.find(reference).orElseThrow();
        try {
            assertNotSame(first, second);
            assertTrue(Arrays.equals(key, first));
            assertTrue(Arrays.equals(key, second));
            first[0] ^= 1;
            assertTrue(Arrays.equals(key, second));
        } finally {
            Arrays.fill(first, (byte) 0);
            Arrays.fill(second, (byte) 0);
        }
        assertTrue(store.delete(reference));
        assertFalse(store.delete(reference));
        assertTrue(store.find(reference).isEmpty());
    }

    @Test
    void shouldRefuseDuplicateCreationWithoutReplacingOriginalKey() {
        store.create(reference, key);
        byte[] replacement = key.clone();
        replacement[0] ^= 1;
        try {
            assertThrows(CredentialStoreUnavailableException.class, () -> store.create(reference, replacement));
            byte[] actual = store.find(reference).orElseThrow();
            try {
                assertTrue(Arrays.equals(key, actual));
            } finally {
                Arrays.fill(actual, (byte) 0);
            }
        } finally {
            Arrays.fill(replacement, (byte) 0);
        }
    }

    @Test
    void shouldIsolateNamespacesAndReadFromNewAdapterInstance() {
        store.create(reference, key);
        var isolated = new WindowsCredentialManagerKeyStore(namespace + ".isolated");
        assertTrue(isolated.find(reference).isEmpty());
        assertFalse(isolated.delete(reference));
        byte[] restored = new WindowsCredentialManagerKeyStore(namespace).find(reference).orElseThrow();
        try {
            assertTrue(Arrays.equals(key, restored));
        } finally {
            Arrays.fill(restored, (byte) 0);
        }
    }

    @Test
    void shouldAllowOnlyOneConcurrentCreationForSameReference() throws Exception {
        byte[] replacement = key.clone();
        replacement[0] ^= 1;
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> createAfterRelease(key, ready, start));
            var second = workers.submit(() -> createAfterRelease(replacement, ready, start));
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
            } finally {
                start.countDown();
            }
            boolean firstCreated = first.get(10, TimeUnit.SECONDS);
            boolean secondCreated = second.get(10, TimeUnit.SECONDS);
            assertNotEquals(firstCreated, secondCreated);
            byte[] restored = store.find(reference).orElseThrow();
            try {
                assertTrue(Arrays.equals(firstCreated ? key : replacement, restored));
            } finally {
                Arrays.fill(restored, (byte) 0);
            }
        } finally {
            Arrays.fill(replacement, (byte) 0);
        }
    }

    private boolean createAfterRelease(byte[] candidate, CountDownLatch ready, CountDownLatch start)
        throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Concurrent creation was not released");
        }
        try {
            store.create(reference, candidate);
            return true;
        } catch (CredentialStoreUnavailableException failure) {
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            return false;
        }
    }

    @Test
    void shouldReadPersistedKeyFromNewJvmWithoutPassingSecretToProcess() throws Exception {
        store.create(reference, key);
        String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(java, "-cp", classpath, RestartProbe.class.getName(),
            namespace, reference.value().toString()).start();
        byte[] expectedDigest = MessageDigest.getInstance("SHA-256").digest(key);
        try {
            // 子进程只接收随机 DEK 的摘要，正文不经过命令行、环境变量或标准输出。
            try (var input = process.getOutputStream()) {
                input.write(expectedDigest);
            }
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "Native probe timed out");
            assertEquals(0, process.exitValue(), "Native probe failed");
        } finally {
            Arrays.fill(expectedDigest, (byte) 0);
            if (process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(5, TimeUnit.SECONDS), "Native probe did not terminate");
            }
        }
    }

    /** 新 JVM 的只读探针，结果只通过退出码表达。 */
    public static final class RestartProbe {
        /**
         * 按测试引用读取 DEK 并比较摘要。
         *
         * @param args 非敏感的测试命名空间与 UUID
         * @throws Exception 当平台读取或摘要计算失败时抛出
         */
        public static void main(String[] args) throws Exception {
            var store = new WindowsCredentialManagerKeyStore(args[0]);
            var reference = new CredentialReference(UUID.fromString(args[1]));
            byte[] expected = System.in.readNBytes(32);
            byte[] actual = store.find(reference).orElseThrow();
            byte[] digest = null;
            boolean matches;
            try {
                digest = MessageDigest.getInstance("SHA-256").digest(actual);
                matches = expected.length == 32 && MessageDigest.isEqual(expected, digest);
            } finally {
                Arrays.fill(expected, (byte) 0);
                Arrays.fill(actual, (byte) 0);
                if (digest != null) {
                    Arrays.fill(digest, (byte) 0);
                }
            }
            if (!matches) {
                System.exit(1);
            }
        }
    }
}
