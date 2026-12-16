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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.LinkOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.FileAttribute;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.AdditionalAnswers.delegatesTo;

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
        // 模拟 Bootstrap 已准备的当前用户专用目录，避免继承管理员组所有权。
        var currentUser = directory.getFileSystem().getUserPrincipalLookupService()
            .lookupPrincipalByName(System.getProperty("user.name"));
        Files.setOwner(directory, currentUser);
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

    @ParameterizedTest
    @ValueSource(strings = {"INITIALIZE", "STORE", "RESOLVE", "DELETE"})
    void shouldRejectBroadAclBeforeAccessingCredentialResources(String operation) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(directory, AclFileAttributeView.class);
        assumeTrue(acl != null, "Requires an ACL file system");
        var currentUser = directory.getFileSystem().getUserPrincipalLookupService()
            .lookupPrincipalByName(System.getProperty("user.name"));
        var otherPrincipal = Files.getFileAttributeView(directory.getParent(), AclFileAttributeView.class)
            .getAcl().stream().filter(entry -> entry.type() == AclEntryType.ALLOW)
            .map(AclEntry::principal).filter(principal -> !principal.equals(currentUser)).findFirst();
        assumeTrue(otherPrincipal.isPresent(), "Fixture parent has no other allowed principal");

        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            store.store(reference, material);
        }
        byte[] originalFile = Files.readAllBytes(file());
        byte[] originalKey = keys.values.get(reference).clone();
        var originalAcl = acl.getAcl();
        var broad = new ArrayList<>(originalAcl);
        broad.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW)
            .setPrincipal(otherPrincipal.orElseThrow()).setPermissions(AclEntryPermission.READ_DATA).build());
        try {
            acl.setAcl(broad);
            var effectiveAcl = acl.getAcl();
            events.list.clear();
            try (var replacement = new PasswordCredentialMaterial(new char[1])) {
                var failure = assertThrows(CredentialStoreUnavailableException.class, () -> {
                    switch (operation) {
                        case "INITIALIZE" -> new AesGcmCredentialFileStore(directory, keys);
                        case "STORE" -> store.store(reference, replacement);
                        case "RESOLVE" -> store.resolve(reference).ifPresent(credential -> credential.close());
                        case "DELETE" -> store.delete(reference);
                        default -> throw new AssertionError("Unsupported test operation");
                    }
                });
                assertEquals(CredentialStoreFailure.ACCESS_DENIED, failure.reason());
                assertInstanceOf(AccessDeniedException.class, failure.getCause());
            }
            assertEquals(effectiveAcl, acl.getAcl());
            assertTrue(Arrays.equals(originalFile, Files.readAllBytes(file())));
            assertTrue(Arrays.equals(originalKey, keys.values.get(reference)));
            assertEquals(1, keys.created);
            assertEquals(1, events.list.stream().filter(event -> event.getLevel() == Level.ERROR).count());
            assertTrue(logOutput().contains("stage=VERIFY_DIRECTORY"));
            assertFalse(logOutput().contains(directory.toString()));
            assertNoTemporaryFiles();
        } finally {
            Arrays.fill(originalKey, (byte) 0);
            acl.setAcl(originalAcl);
        }
        assertEquals(0, resolvedPasswordLength(store, reference));
    }

    @ParameterizedTest
    @ValueSource(strings = {"STORE", "RESOLVE", "DELETE"})
    void shouldSerializeFirstStoreWithSameReferenceOperation(String operation) throws Exception {
        var store = new AesGcmCredentialFileStore(directory, keys);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean firstRead = new AtomicBoolean(true);
        keys.beforeFind = target -> {
            if (firstRead.compareAndSet(true, false)) {
                entered.countDown();
                awaitRelease(release);
            }
        };
        try (var firstMaterial = new PasswordCredentialMaterial(new char[1]);
             var secondMaterial = new PasswordCredentialMaterial(new char[2])) {
            RunningTask<Integer> first = startTask(() -> {
                store.store(reference, firstMaterial);
                return 1;
            });
            RunningTask<Integer> second = null;
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                second = startTask(() -> switch (operation) {
                    case "STORE" -> {
                        store.store(reference, secondMaterial);
                        yield 2;
                    }
                    case "RESOLVE" -> resolvedPasswordLength(store, reference);
                    case "DELETE" -> store.delete(reference) ? 0 : -1;
                    default -> throw new AssertionError(operation);
                });
                assertBlockedBy(second.thread(), first.thread());
            } finally {
                release.countDown();
                finish(first);
                if (second != null) {
                    finish(second);
                }
            }
            assertNotNull(second);
            int expected = switch (operation) {
                case "STORE" -> 2;
                case "RESOLVE" -> 1;
                default -> 0;
            };
            assertEquals(expected, second.result().get(5, TimeUnit.SECONDS));
            assertEquals(1, keys.created);
            if (operation.equals("DELETE")) {
                assertTrue(store.resolve(reference).isEmpty());
                assertFalse(keys.values.containsKey(reference));
            } else {
                assertEquals(operation.equals("STORE") ? 2 : 1, resolvedPasswordLength(store, reference));
            }
        }
        assertNoTemporaryFiles();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldSerializeResolveAndDeleteInBothOrders(boolean resolveFirst) throws Exception {
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[1])) {
            store.store(reference, material);
        }
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Consumer<CredentialReference> pause = target -> {
            entered.countDown();
            awaitRelease(release);
        };
        if (resolveFirst) {
            keys.beforeFind = pause;
        } else {
            keys.beforeDelete = pause;
        }
        RunningTask<Integer> first = startTask(() -> resolveFirst
            ? resolvedPasswordLength(store, reference) : (store.delete(reference) ? 0 : -1));
        RunningTask<Integer> second = null;
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            second = startTask(() -> resolveFirst ? (store.delete(reference) ? 0 : -1)
                : (store.resolve(reference).isEmpty() ? 0 : -1));
            assertBlockedBy(second.thread(), first.thread());
        } finally {
            release.countDown();
            finish(first);
            if (second != null) {
                finish(second);
            }
        }
        assertEquals(resolveFirst ? 1 : 0, first.result().get(5, TimeUnit.SECONDS));
        assertNotNull(second);
        assertEquals(0, second.result().get(5, TimeUnit.SECONDS));
        assertFalse(Files.exists(file()));
        assertFalse(keys.values.containsKey(reference));
    }

    @Test
    void shouldAllowDifferentLockStripesToProgressIndependently() throws Exception {
        var store = new AesGcmCredentialFileStore(directory, keys);
        CredentialReference other;
        do {
            other = new CredentialReference(UUID.randomUUID());
        } while (Math.floorMod(other.value().hashCode(), 64)
            == Math.floorMod(reference.value().hashCode(), 64));
        CredentialReference independent = other;
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        keys.beforeFind = target -> {
            if (target.equals(reference)) {
                entered.countDown();
                awaitRelease(release);
            }
        };
        try (var firstMaterial = new PasswordCredentialMaterial(new char[1]);
             var otherMaterial = new PasswordCredentialMaterial(new char[2])) {
            RunningTask<Integer> first = startTask(() -> {
                store.store(reference, firstMaterial);
                return 1;
            });
            RunningTask<Integer> second = null;
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                second = startTask(() -> {
                    store.store(independent, otherMaterial);
                    return resolvedPasswordLength(store, independent);
                });
                assertEquals(2, second.result().get(5, TimeUnit.SECONDS));
                assertFalse(first.result().isDone());
            } finally {
                release.countDown();
                finish(first);
                if (second != null) {
                    finish(second);
                }
            }
        }
        assertEquals(2, keys.created);
        assertNoTemporaryFiles();
    }

    @ParameterizedTest
    @ValueSource(strings = {"CREATE_TEMP", "PARTIAL_WRITE", "FORCE", "MOVE"})
    void shouldKeepPreviousCredentialAndKeyWhenUpdateFails(String phase) throws Exception {
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var original = new PasswordCredentialMaterial(new char[1]);
             var replacement = new PasswordCredentialMaterial(new char[2])) {
            store.store(reference, original);
            byte[] oldFile = Files.readAllBytes(file());
            byte[] oldKey = keys.values.get(reference).clone();
            try {
                if (phase.equals("CREATE_TEMP") || phase.equals("MOVE")) {
                    Path canonicalDirectory = directory.toRealPath();
                    try (MockedStatic<Files> files = mockStatic(Files.class, CALLS_REAL_METHODS)) {
                        if (phase.equals("CREATE_TEMP")) {
                            files.when(() -> Files.createTempFile(eq(canonicalDirectory),
                                eq(".credential-"), eq(".tmp"), any(FileAttribute.class)))
                                .thenThrow(new IOException("synthetic-create-failure"));
                        } else {
                            files.when(() -> Files.move(any(Path.class), eq(file()), eq(StandardCopyOption.ATOMIC_MOVE)))
                                .thenThrow(new IOException("synthetic-move-failure"));
                        }
                        CredentialStoreUnavailableException failure = assertThrows(
                            CredentialStoreUnavailableException.class, () -> store.store(reference, replacement)
                        );
                        assertEquals(CredentialStoreFailure.IO_FAILURE, failure.reason());
                        assertEquals(phase.equals("CREATE_TEMP") ? "synthetic-create-failure" : "synthetic-move-failure",
                            failure.getCause().getMessage());
                    }
                } else {
                    try (MockedStatic<FileChannel> channels = mockStatic(FileChannel.class, CALLS_REAL_METHODS)) {
                        channels.when(() -> FileChannel.open(any(Path.class),
                            eq(StandardOpenOption.WRITE), eq(LinkOption.NOFOLLOW_LINKS)))
                            .thenAnswer(invocation -> {
                                FileChannel real = (FileChannel) invocation.callRealMethod();
                                FileChannel failing = mock(FileChannel.class, delegatesTo(real));
                                if (phase.equals("PARTIAL_WRITE")) {
                                    doAnswer(write -> {
                                        ByteBuffer content = write.getArgument(0);
                                        content.limit(Math.min(content.limit(), 2));
                                        real.write(content);
                                        throw new IOException("synthetic-partial-write");
                                    }).when(failing).write(any(ByteBuffer.class));
                                } else {
                                    doAnswer(force -> { throw new IOException("synthetic-force-failure"); })
                                        .when(failing).force(true);
                                }
                                return failing;
                            });
                        CredentialStoreUnavailableException failure = assertThrows(
                            CredentialStoreUnavailableException.class, () -> store.store(reference, replacement)
                        );
                        assertEquals(CredentialStoreFailure.IO_FAILURE, failure.reason());
                        assertEquals(phase.equals("PARTIAL_WRITE") ? "synthetic-partial-write" : "synthetic-force-failure",
                            failure.getCause().getMessage());
                    }
                }
                assertTrue(Arrays.equals(oldFile, Files.readAllBytes(file())));
                assertTrue(Arrays.equals(oldKey, keys.values.get(reference)));
                assertEquals(1, resolvedPasswordLength(store, reference));
                assertNoTemporaryFiles();
                store.store(reference, replacement);
                assertEquals(2, resolvedPasswordLength(store, reference));
                assertEquals(1, keys.created);
            } finally {
                Arrays.fill(oldKey, (byte) 0);
            }
        }
    }

    @Test
    void shouldKeepKeyAndFileWhenFileDeletionFails() throws IOException {
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[1])) {
            store.store(reference, material);
        }
        try (MockedStatic<Files> files = mockStatic(Files.class, CALLS_REAL_METHODS)) {
            files.when(() -> Files.deleteIfExists(any(Path.class)))
                .thenThrow(new IOException("synthetic-delete-failure"));
            assertThrows(CredentialStoreUnavailableException.class, () -> store.delete(reference));
        }
        assertTrue(keys.values.containsKey(reference));
        assertEquals(1, resolvedPasswordLength(store, reference));
        assertTrue(store.delete(reference));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldRecoverFirstStoreWhenKeyCreationReportsFailure(boolean keyWasPersisted) throws IOException {
        var store = new AesGcmCredentialFileStore(directory, keys);
        keys.failCreate = true;
        keys.failAfterCreate = keyWasPersisted;
        try (var material = new PasswordCredentialMaterial(new char[1])) {
            assertThrows(CredentialStoreUnavailableException.class, () -> store.store(reference, material));
            assertFalse(Files.exists(file()));
            assertEquals(keyWasPersisted, keys.values.containsKey(reference));
            assertNoTemporaryFiles();
            keys.failCreate = false;
            store.store(reference, material);
            assertEquals(1, keys.created);
            assertEquals(1, resolvedPasswordLength(store, reference));
        }
    }

    @Test
    void shouldRefuseToReplaceExistingCiphertextWhoseKeyIsMissing() throws IOException {
        var store = new AesGcmCredentialFileStore(directory, keys);
        try (var material = new PasswordCredentialMaterial(new char[1]);
             var replacement = new PasswordCredentialMaterial(new char[2])) {
            store.store(reference, material);
            byte[] originalFile = Files.readAllBytes(file());
            byte[] removed = keys.values.remove(reference);
            try {
                assertEquals(CredentialStoreFailure.KEY_MISSING,
                    assertThrows(CredentialStoreUnavailableException.class,
                        () -> store.store(reference, replacement)).reason());
                assertTrue(Arrays.equals(originalFile, Files.readAllBytes(file())));
                assertEquals(1, keys.created);
                assertNoTemporaryFiles();
            } finally {
                Arrays.fill(removed, (byte) 0);
            }
        }
    }

    private void assertNoTemporaryFiles() throws IOException {
        try (var files = Files.list(directory)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    private static int resolvedPasswordLength(AesGcmCredentialFileStore store, CredentialReference target) {
        try (var material = store.resolve(target).orElseThrow()) {
            char[] password = ((PasswordCredentialMaterial) material).copyPassword();
            try {
                return password.length;
            } finally {
                Arrays.fill(password, '\0');
            }
        }
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for test release");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Test worker interrupted", exception);
        }
    }

    private static <T> RunningTask<T> startTask(Callable<T> action) {
        FutureTask<T> result = new FutureTask<>(action);
        return new RunningTask<>(Thread.ofPlatform().start(result), result);
    }

    private static void assertBlockedBy(Thread waiting, Thread owner) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            ThreadInfo state = ManagementFactory.getThreadMXBean().getThreadInfo(waiting.threadId());
            if (state != null && state.getThreadState() == Thread.State.BLOCKED
                && state.getLockOwnerId() == owner.threadId()) {
                return;
            }
            if (!waiting.isAlive()) {
                fail("Competing operation completed before the credential lock was released");
            }
            Thread.sleep(1);
        }
        fail("Competing operation did not block on the expected lock owner");
    }

    private static void finish(RunningTask<?> task) throws Exception {
        task.thread().join(5_000);
        if (task.thread().isAlive()) {
            task.thread().interrupt();
            fail("Test worker did not finish after release");
        }
        task.result().get(5, TimeUnit.SECONDS);
    }

    private record RunningTask<T>(Thread thread, FutureTask<T> result) {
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
        private final Map<CredentialReference, byte[]> values = new ConcurrentHashMap<>();
        private volatile Consumer<CredentialReference> beforeFind = ignored -> { };
        private volatile Consumer<CredentialReference> beforeDelete = ignored -> { };
        private CredentialStoreUnavailableException readFailure;
        private CredentialStoreUnavailableException deleteFailure;
        private int created;
        private boolean failCreate;
        private boolean failAfterCreate;

        @Override
        public Optional<byte[]> find(CredentialReference reference) {
            beforeFind.accept(reference);
            if (readFailure != null) {
                throw readFailure;
            }
            return Optional.ofNullable(values.get(reference)).map(byte[]::clone);
        }

        @Override
        public synchronized void create(CredentialReference reference, byte[] encryptionKey) {
            if (failCreate && !failAfterCreate) {
                throw new CredentialStoreUnavailableException();
            }
            if (values.containsKey(reference)) {
                throw new CredentialStoreUnavailableException();
            }
            values.put(reference, encryptionKey.clone());
            created++;
            if (failCreate) {
                throw new CredentialStoreUnavailableException();
            }
        }

        @Override
        public boolean delete(CredentialReference reference) {
            beforeDelete.accept(reference);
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
