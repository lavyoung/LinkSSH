package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreFailure;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

/**
 * 在真实文件系统验证操作日志、文件更新、失败恢复及平台权限约束。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class AesGcmCredentialFileStoreTest {

    @TempDir
    Path directory;

    private final Logger logger = (Logger) LoggerFactory.getLogger(AesGcmCredentialFileStore.class);
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();
    private final TestKeyStore keys = new TestKeyStore();
    private final CredentialReference reference = new CredentialReference(UUID.randomUUID());
    private Level previousLevel;
    private boolean previousAdditivity;

    @BeforeEach
    void prepareDirectoryAndCaptureLogs() throws IOException {
        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        } else {
            AclFileAttributeView acl = Files.getFileAttributeView(directory, AclFileAttributeView.class);
            assertNotNull(acl);
            AclEntry owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW)
                .setPrincipal(acl.getOwner()).setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build();
            acl.setAcl(List.of(owner));
        }
        previousLevel = logger.getLevel();
        previousAdditivity = logger.isAdditive();
        logger.setAdditive(false);
        logger.setLevel(Level.DEBUG);
        events.start();
        logger.addAppender(events);
    }

    @AfterEach
    void restoreLoggerAndClearKeys() {
        logger.detachAppender(events);
        logger.setLevel(previousLevel);
        logger.setAdditive(previousAdditivity);
        events.stop();
        keys.values.values().forEach(key -> Arrays.fill(key, (byte) 0));
    }

    @Test
    void shouldLogInitializationAndSuccessfulLifecycle() throws IOException {
        AesGcmCredentialFileStore store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            store.store(reference, material);
            try (var restored = store.resolve(reference).orElseThrow()) {
                assertInstanceOf(PasswordCredentialMaterial.class, restored);
            }
            assertTrue(store.delete(reference));
            assertFalse(store.delete(reference));
            assertTrue(store.resolve(reference).isEmpty());
        }
        assertTrue(events.list.stream().anyMatch(event -> event.getLevel() == Level.INFO
            && event.getFormattedMessage().contains("initialized")));
        assertTrue(events.list.stream().anyMatch(event -> event.getLevel() == Level.INFO
            && event.getFormattedMessage().contains("action=CREATED")));
        assertTrue(events.list.stream().anyMatch(event -> event.getLevel() == Level.INFO
            && event.getFormattedMessage().contains("fileDeleted=true")));
        assertTrue(events.list.stream().anyMatch(event -> event.getLevel() == Level.DEBUG
            && event.getFormattedMessage().contains("found=false")));
        assertTrue(events.list.stream().noneMatch(event -> event.getLevel() == Level.ERROR));
        assertFalse(logOutput().contains(directory.toString()));
        try (var files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void shouldUpdateWithSameKeyAndFreshNonce() throws IOException {
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var first = new PasswordCredentialMaterial(new char[0]);
             var second = new PasswordCredentialMaterial(new char[1])) {
            store.store(reference, first);
            byte[] originalKey = keys.values.get(reference).clone();
            byte[] originalFile = Files.readAllBytes(file());
            try {
                store.store(reference, second);
                assertEquals(1, keys.created);
                assertTrue(Arrays.equals(originalKey, keys.values.get(reference)));
                byte[] updatedFile = Files.readAllBytes(file());
                assertFalse(Arrays.equals(Arrays.copyOfRange(originalFile, 7, 19),
                    Arrays.copyOfRange(updatedFile, 7, 19)));
                try (var restored = store.resolve(reference).orElseThrow()) {
                    char[] password = ((PasswordCredentialMaterial) restored).copyPassword();
                    try {
                        assertEquals(1, password.length);
                    } finally {
                        Arrays.fill(password, '\0');
                    }
                }
                assertTrue(logOutput().contains("action=UPDATED"));
            } finally {
                Arrays.fill(originalKey, (byte) 0);
            }
        }
    }

    @Test
    void shouldPreserveCauseAndLogOnlySanitizedDiagnosticsOnce() {
        var store = new AesGcmCredentialFileStore(directory, keys);
        String marker = "synthetic-private-diagnostic";
        IOException cause = new IOException(marker + directory);
        cause.addSuppressed(new IOException(marker));
        keys.readFailure = new CredentialStoreUnavailableException(
            CredentialStoreFailure.STORAGE_UNAVAILABLE, cause
        );
        CredentialStoreUnavailableException failure = assertThrows(
            CredentialStoreUnavailableException.class, () -> store.resolve(reference)
        );
        assertSame(cause, failure.getCause());
        assertEquals("Credential store is unavailable", failure.getMessage());
        List<ILoggingEvent> errors = events.list.stream()
            .filter(event -> event.getLevel() == Level.ERROR).toList();
        assertEquals(1, errors.size());
        assertTrue(logOutput().contains("stage=READ_KEY"));
        assertTrue(logOutput().contains("reason=STORAGE_UNAVAILABLE"));
        assertTrue(logOutput().contains(IOException.class.getName()));
        assertTrue(logOutput().contains("Suppressed"));
        assertFalse(logOutput().contains(marker));
        assertFalse(logOutput().contains(directory.toString()));
    }

    @Test
    void shouldClassifyMissingKeyAndAuthenticationFailure() throws IOException {
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            store.store(reference, material);
        }
        byte[] removed = keys.values.remove(reference);
        try {
            assertEquals(CredentialStoreFailure.KEY_MISSING,
                assertThrows(CredentialStoreUnavailableException.class,
                    () -> store.resolve(reference)).reason());
        } finally {
            keys.values.put(reference, removed);
        }
        byte[] damaged = Files.readAllBytes(file());
        damaged[damaged.length - 1] ^= 1;
        Files.write(file(), damaged);
        CredentialStoreUnavailableException failure = assertThrows(
            CredentialStoreUnavailableException.class, () -> store.resolve(reference)
        );
        assertEquals(CredentialStoreFailure.AUTHENTICATION_FAILED, failure.reason());
        assertNotNull(failure.getCause());
    }

    @Test
    void shouldRetryDeletionAfterKeyRemovalFails() throws IOException {
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            store.store(reference, material);
        }
        keys.deleteFailure = new CredentialStoreUnavailableException(new IOException("synthetic"));
        assertThrows(CredentialStoreUnavailableException.class, () -> store.delete(reference));
        assertFalse(Files.exists(file()));
        assertTrue(keys.values.containsKey(reference));
        assertTrue(logOutput().contains("stage=DELETE_KEY"));
        keys.deleteFailure = null;
        assertTrue(store.delete(reference));
        assertFalse(store.delete(reference));
    }

    @Test
    void shouldPreservePrimaryFailureWhenTemporaryCleanupAlsoFails() throws IOException {
        var store = new AesGcmCredentialFileStore(directory, keys);
        IOException primary = new AccessDeniedException("synthetic-move-path");
        IOException cleanup = new IOException("synthetic-cleanup-path");
        try (MockedStatic<Files> files = mockStatic(Files.class, CALLS_REAL_METHODS);
             var material = new PasswordCredentialMaterial(new char[0])) {
            files.when(() -> Files.move(any(Path.class), eq(file()), eq(StandardCopyOption.ATOMIC_MOVE)))
                .thenThrow(primary);
            files.when(() -> Files.deleteIfExists(any(Path.class))).thenThrow(cleanup);
            CredentialStoreUnavailableException failure = assertThrows(
                CredentialStoreUnavailableException.class, () -> store.store(reference, material)
            );
            assertEquals(CredentialStoreFailure.ACCESS_DENIED, failure.reason());
            assertSame(primary, failure.getCause());
            assertSame(cleanup, primary.getSuppressed()[0]);
        }
        assertFalse(logOutput().contains("synthetic-move-path"));
        assertFalse(logOutput().contains("synthetic-cleanup-path"));
        assertTrue(keys.values.containsKey(reference));
    }

    @Test
    void shouldReportUnsupportedAtomicMoveAndReuseOrphanKeyOnRetry() throws IOException {
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            try (MockedStatic<Files> files = mockStatic(Files.class, CALLS_REAL_METHODS)) {
                files.when(() -> Files.move(any(Path.class), eq(file()), eq(StandardCopyOption.ATOMIC_MOVE)))
                    .thenThrow(new AtomicMoveNotSupportedException("synthetic-source", "synthetic-target", "synthetic"));
                CredentialStoreUnavailableException failure = assertThrows(
                    CredentialStoreUnavailableException.class, () -> store.store(reference, material)
                );
                assertEquals(CredentialStoreFailure.ATOMIC_MOVE_UNSUPPORTED, failure.reason());
            }
            try (var files = Files.list(directory)) {
                assertEquals(0, files.count());
            }
            store.store(reference, material);
            assertEquals(1, keys.created);
            assertTrue(Files.isRegularFile(file()));
        }
    }

    @Test
    void shouldCreatePosixFilesWithOwnerReadWriteOnly() throws IOException {
        assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            store.store(reference, material);
        }
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file()));
    }

    @Test
    void shouldRejectBroadPosixDirectoryPermissions() throws IOException {
        assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-xr-x"));
        try {
            CredentialStoreUnavailableException failure = assertThrows(
                CredentialStoreUnavailableException.class,
                () -> new AesGcmCredentialFileStore(directory, keys)
            );
            assertEquals(CredentialStoreFailure.ACCESS_DENIED, failure.reason());
        } finally {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        }
    }

    private Path file() {
        return directory.resolve(reference.value() + ".cred");
    }

    private String logOutput() {
        StringBuilder output = new StringBuilder();
        for (ILoggingEvent event : events.list) {
            output.append(event.getFormattedMessage());
            if (event.getThrowableProxy() != null) {
                output.append(ThrowableProxyUtil.asString(event.getThrowableProxy()));
            }
        }
        return output.toString();
    }

    private static final class TestKeyStore implements CredentialEncryptionKeyStore {
        private final Map<CredentialReference, byte[]> values = new HashMap<>();
        private CredentialStoreUnavailableException readFailure;
        private CredentialStoreUnavailableException deleteFailure;
        private int created;

        @Override
        public Optional<byte[]> find(CredentialReference reference) {
            if (readFailure != null) {
                throw readFailure;
            }
            return Optional.ofNullable(values.get(reference)).map(byte[]::clone);
        }

        @Override
        public void create(CredentialReference reference, byte[] encryptionKey) {
            if (values.containsKey(reference)) {
                throw new CredentialStoreUnavailableException();
            }
            values.put(reference, encryptionKey.clone());
            created++;
        }

        @Override
        public boolean delete(CredentialReference reference) {
            if (deleteFailure != null) {
                throw deleteFailure;
            }
            byte[] removed = values.remove(reference);
            if (removed == null) {
                return false;
            }
            Arrays.fill(removed, (byte) 0);
            return true;
        }
    }
}
