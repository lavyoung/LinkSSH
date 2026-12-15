package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreFailure;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialStorePort;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 组合平台密钥存储与 AES-GCM 凭据文件的本地存储适配器。
 *
 * <p>凭据目录由 Bootstrap 创建并限制访问权限。同一目录必须只装配一个
 * 本适配器实例，并由 Bootstrap 保证只有一个后端进程作为写入者。</p>
 *
 * <p>同一凭据的操作使用固定数量的分段锁串行化。首次保存失败可以留下
 * 孤立 DEK，更新复用现有 DEK，删除先移除密文再移除 DEK。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class AesGcmCredentialFileStore implements SshCredentialStorePort {

    /**
     * 仅在本适配器操作边界记录经过脱敏的诊断。
     */
    private static final Logger LOG = LoggerFactory.getLogger(AesGcmCredentialFileStore.class);

    /**
     * 每个凭据使用独立的 256 位 DEK。
     */
    private static final int KEY_BYTES = 32;

    /**
     * 固定锁数量，避免随着凭据数量增长而持续分配锁。
     */
    private static final int LOCK_COUNT = 64;

    /**
     * 经过规范化的应用专用凭据目录。
     */
    private final Path directory;

    /**
     * 负责平台安全存储中的 DEK 创建、读取和删除。
     */
    private final CredentialEncryptionKeyStore keyStore;

    /**
     * 负责文件格式与认证加解密。
     */
    private final CredentialFileCodec codec = new CredentialFileCodec();

    /**
     * 只用于首次保存时生成新的 DEK。
     */
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * 同一引用始终映射到同一个锁。
     */
    private final Object[] locks = new Object[LOCK_COUNT];

    /**
     * 创建本地凭据文件存储。
     *
     * @param directory 已创建并限制为所有者访问的凭据目录
     * @param keyStore  当前平台的数据加密密钥存储
     * @throws NullPointerException                当任一参数为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当目录不存在、
     *                                             权限不符合要求或文件系统不支持权限检查时抛出
     */
    public AesGcmCredentialFileStore(Path directory, CredentialEncryptionKeyStore keyStore) {
        Objects.requireNonNull(directory, "Credential directory must not be null");
        this.keyStore = Objects.requireNonNull(keyStore, "Credential key store must not be null");
        long started = System.nanoTime();
        try {
            Path normalized = directory.toAbsolutePath().normalize();
            if (Files.isSymbolicLink(normalized)) {
                throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
            }
            this.directory = normalized.toRealPath();
            verifyDirectory();
        } catch (IOException | UnsupportedOperationException | SecurityException |
                 CredentialStoreUnavailableException e) {
            throw reportFailure("INITIALIZE", "VERIFY_DIRECTORY", null, started, e);
        }

        for (int index = 0; index < locks.length; index++) {
            locks[index] = new Object();
        }
        LOG.info("Credential store initialized adapter={} elapsedMs={}",
            getClass().getSimpleName(), elapsedMillis(started));
    }

    /**
     * 保存或完整替换指定凭据。
     *
     * <p>替换时复用已有 DEK。已有文件却缺少 DEK 时报告失败，
     * 防止生成新密钥掩盖凭据丢失。调用方仍负责关闭原始凭据材料。</p>
     *
     * @param reference          凭据的稳定引用
     * @param credentialMaterial 需要保存的短生命周期凭据材料
     * @throws NullPointerException                当任一参数为 {@code null} 时抛出
     * @throws IllegalArgumentException            当凭据字段超过格式上限时抛出
     * @throws IllegalStateException               当凭据材料已经关闭时抛出
     * @throws CredentialStoreUnavailableException 当平台密钥存储、
     *                                             文件写入、临时文件清理或原子移动失败时抛出
     */
    @Override
    public void store(CredentialReference reference, SshCredentialMaterial credentialMaterial) {
        Objects.requireNonNull(reference, "Credential reference must not be null");
        Objects.requireNonNull(credentialMaterial, "Credential material must not be null");

        synchronized (lockFor(reference)) {
            byte[] key = null;
            long started = System.nanoTime();
            String stage = "VERIFY_DIRECTORY";
            try {
                verifyDirectory();
                Path target = pathFor(reference);
                stage = "CHECK_FILE";
                boolean filePresent = regularFileExists(target);
                stage = "READ_KEY";
                key = keyStore.find(reference).orElse(null);

                if (key == null) {
                    if (filePresent) {
                        throw new CredentialStoreUnavailableException(CredentialStoreFailure.KEY_MISSING);
                    }

                    key = new byte[KEY_BYTES];
                    secureRandom.nextBytes(key);
                    stage = "CREATE_KEY";
                    keyStore.create(reference, key);
                }

                validateStoredKey(key);
                stage = "ENCODE";
                byte[] encryptedFile = codec.encode(reference, credentialMaterial, key);
                stage = "WRITE_FILE";
                writeAtomically(target, encryptedFile);
                LOG.info("Credential stored credential={} action={} elapsedMs={}",
                    reference.value(), filePresent ? "UPDATED" : "CREATED", elapsedMillis(started));
            } catch (IOException | UnsupportedOperationException | SecurityException |
                     CredentialStoreUnavailableException e) {
                throw reportFailure("STORE", stage, reference, started, e);
            } finally {
                if (key != null) {
                    Arrays.fill(key, (byte) 0);
                }
            }
        }
    }

    /**
     * 删除凭据文件并清理对应的 DEK。
     *
     * <p>文件删除失败时保留 DEK。文件删除成功但 DEK 删除失败时报告失败，
     * 允许调用方再次请求删除以完成清理。</p>
     *
     * @param reference 需要删除的凭据引用
     * @return 移除了凭据文件或遗留 DEK 时返回 {@code true}；
     * 两者均不存在时返回 {@code false}
     * @throws NullPointerException                当引用为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当任一资源无法完成删除时抛出
     */
    @Override
    public boolean delete(CredentialReference reference) {
        Objects.requireNonNull(reference, "Credential reference must not be null");

        synchronized (lockFor(reference)) {
            long started = System.nanoTime();
            String stage = "VERIFY_DIRECTORY";
            try {
                verifyDirectory();
                Path target = pathFor(reference);
                boolean fileDeleted = false;

                stage = "DELETE_FILE";
                if (regularFileExists(target)) {
                    fileDeleted = Files.deleteIfExists(target);
                }

                stage = "DELETE_KEY";
                boolean keyDeleted = keyStore.delete(reference);
                LOG.info("Credential deleted credential={} fileDeleted={} keyDeleted={} elapsedMs={}",
                    reference.value(), fileDeleted, keyDeleted, elapsedMillis(started));
                return fileDeleted || keyDeleted;
            } catch (IOException | UnsupportedOperationException | SecurityException |
                     CredentialStoreUnavailableException e) {
                throw reportFailure("DELETE", stage, reference, started, e);
            }
        }
    }

    /**
     * 按引用解析一份新的凭据材料。
     *
     * @param reference 需要解析的凭据引用
     * @return 新的凭据材料；确认凭据文件不存在时返回空结果
     * @throws NullPointerException                当引用为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当存储不可用、
     *                                             已有文件缺少 DEK、文件非法或认证失败时抛出
     */
    @Override
    public Optional<SshCredentialMaterial> resolve(CredentialReference reference) {
        Objects.requireNonNull(reference, "Credential reference must not be null");
        synchronized (lockFor(reference)) {

            byte[] key = null;
            long started = System.nanoTime();
            String stage = "VERIFY_DIRECTORY";

            try {
                verifyDirectory();
                stage = "READ_KEY";
                key = keyStore.find(reference).orElse(null);

                stage = "READ_FILE";
                Path target = pathFor(reference);
                if (!regularFileExists(target)) {
                    LOG.debug("Credential resolved credential={} found=false elapsedMs={}",
                        reference.value(), elapsedMillis(started));
                    return Optional.empty();
                }

                if (key == null) {
                    throw new CredentialStoreUnavailableException(CredentialStoreFailure.KEY_MISSING);
                }

                validateStoredKey(key);
                byte[] encryptedFile = readBounded(target);
                stage = "DECODE";
                SshCredentialMaterial material = codec.decode(reference, encryptedFile, key);
                LOG.debug("Credential resolved credential={} found=true elapsedMs={}",
                    reference.value(), elapsedMillis(started));
                return Optional.of(material);
            } catch (IOException | UnsupportedOperationException | SecurityException |
                     CredentialStoreUnavailableException e) {
                throw reportFailure("RESOLVE", stage, reference, started, e);
            } finally {
                if (key != null) {
                    Arrays.fill(key, (byte) 0);
                }
            }
        }
    }

    private byte[] readBounded(Path target) throws IOException {
        try (InputStream input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
            byte[] content = input.readNBytes(CredentialFileCodec.MAX_FILE_BYTES + 1);

            if (content.length > CredentialFileCodec.MAX_FILE_BYTES) {
                throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
            }
            return content;
        }
    }


    private Object lockFor(CredentialReference reference) {
        return locks[Math.floorMod(reference.value().hashCode(), locks.length)];
    }

    private Path pathFor(CredentialReference reference) {
        Path target = this.directory.resolve(reference.value() + ".cred").normalize();

        if (!this.directory.equals(target.getParent())) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
        }
        return target;
    }

    private boolean regularFileExists(Path target) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);

            if (!attributes.isRegularFile()) {
                throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
            }

            return true;
        } catch (NoSuchFileException e) {
            return false;
        }
    }

    private void writeAtomically(Path target, byte[] content) throws IOException {
        Path temporary = Files.createTempFile(this.directory, ".credential-", ".tmp", temporaryFilePermissions());

        Throwable primaryFailure = null;
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException | Error exception) {
            primaryFailure = exception;
            throw exception;
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException | RuntimeException cleanupFailure) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(cleanupFailure);
                } else {
                    throw new CredentialStoreUnavailableException(
                        CredentialStoreFailure.CLEANUP_FAILED, cleanupFailure
                    );
                }
            }
        }
    }

    private void validateStoredKey(byte[] key) {
        if (key.length != KEY_BYTES) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_KEY);
        }
    }

    private void verifyDirectory() throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(this.directory, BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory()) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
        }
        PosixFileAttributeView posix = Files.getFileAttributeView(this.directory, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posix != null) {
            Set<PosixFilePermission> expected = PosixFilePermissions.fromString("rwx------");
            if (!posix.readAttributes().permissions().equals(expected)) {
                throw new CredentialStoreUnavailableException(CredentialStoreFailure.ACCESS_DENIED);
            }
            return;
        }

        AclFileAttributeView acl = Files.getFileAttributeView(this.directory, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (acl == null) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.OPERATION_UNSUPPORTED);
        }

        UserPrincipal owner = acl.getOwner();
        List<AclEntry> entries = acl.getAcl();
        boolean ownerAllowed = false;

        for (AclEntry entry : entries) {
            if (entry.type() == AclEntryType.ALLOW) {
                if (!entry.principal().equals(owner)) {
                    throw new CredentialStoreUnavailableException(CredentialStoreFailure.ACCESS_DENIED);
                }
                ownerAllowed = true;
            }
        }

        if (!ownerAllowed) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.ACCESS_DENIED);
        }
    }

    private FileAttribute<?> temporaryFilePermissions() throws IOException {
        if (Files.getFileAttributeView(this.directory, PosixFileAttributeView.class) != null) {
            return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
        }

        UserPrincipal owner = Files.getOwner(this.directory);
        AclEntry entry = AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(owner)
            .setPermissions(EnumSet.allOf(AclEntryPermission.class))
            .build();

        List<AclEntry> entries = List.of(entry);

        return new FileAttribute<List<AclEntry>>() {
            @Override
            public String name() {
                return "acl:acl";
            }

            @Override
            public List<AclEntry> value() {
                return entries;
            }
        };
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private static CredentialStoreUnavailableException reportFailure(
        String operation, String stage, CredentialReference reference, long started, Exception exception
    ) {
        CredentialStoreUnavailableException failure;
        if (exception instanceof CredentialStoreUnavailableException existing) {
            failure = existing;
        } else {
            CredentialStoreFailure reason = switch (exception) {
                case AccessDeniedException ignored -> CredentialStoreFailure.ACCESS_DENIED;
                case SecurityException ignored -> CredentialStoreFailure.ACCESS_DENIED;
                case AtomicMoveNotSupportedException ignored -> CredentialStoreFailure.ATOMIC_MOVE_UNSUPPORTED;
                case UnsupportedOperationException ignored -> CredentialStoreFailure.OPERATION_UNSUPPORTED;
                default -> CredentialStoreFailure.IO_FAILURE;
            };
            failure = new CredentialStoreUnavailableException(reason, exception);
        }

        LOG.error("Credential store failed operation={} stage={} credential={} reason={} elapsedMs={}",
            operation, stage, reference == null ? "-" : reference.value(), failure.reason(),
            elapsedMillis(started), sanitizedTrace(failure, new IdentityHashMap<>(), 0));
        return failure;
    }

    /**
     * 仅复制异常类型及代码位置，防止原始消息或文件名进入普通日志。
     */
    private static Throwable sanitizedTrace(Throwable source, Map<Throwable, Boolean> visited, int depth) {
        if (depth >= 8 || visited.put(source, Boolean.TRUE) != null) {
            return new RuntimeException("Further diagnostic details omitted");
        }
        RuntimeException sanitized = new RuntimeException(source.getClass().getName());
        StackTraceElement[] frames = Arrays.stream(source.getStackTrace()).limit(64)
            .map(frame -> new StackTraceElement(
                frame.getClassName(), frame.getMethodName(), "Source", frame.getLineNumber()
            )).toArray(StackTraceElement[]::new);
        sanitized.setStackTrace(frames);
        if (source.getCause() != null) {
            sanitized.initCause(sanitizedTrace(source.getCause(), visited, depth + 1));
        }
        for (Throwable suppressed : Arrays.stream(source.getSuppressed()).limit(8).toList()) {
            sanitized.addSuppressed(sanitizedTrace(suppressed, visited, depth + 1));
        }
        return sanitized;
    }
}
