package com.lavyoung.ai.linkssh;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 管理本地 Windows 凭据目录及其单写入者生命周期。
 *
 * <p>目录限制为当前用户访问。应用运行期间持有固定锁文件的独占锁，
 * 相同目录的其他协作进程必须取得同一文件锁后才能使用凭据存储。</p>
 *
 * <p>锁文件保持在目录中，应用关闭时释放锁。目录及凭据文件由持久化
 * 存储管理，关闭本对象只释放锁和文件通道。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class LinkSshCredentialDirectory implements AutoCloseable {

    /**
     * 所有使用该目录的后端实例共享的锁文件名。
     */
    private static final String LOCK_FILE_NAME = ".writer.lock";

    /**
     * 已验证权限并解析为真实路径的凭据目录。
     */
    private final Path directory;

    /**
     * 持有锁文件的通道，关闭时释放其文件锁。
     */
    private final FileChannel channel;

    /**
     * 应用生命周期内持有的独占文件锁。
     */
    private final FileLock lock;

    private LinkSshCredentialDirectory(
        Path directory,
        FileChannel channel,
        FileLock lock
    ) {
        this.directory = directory;
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * 准备受限目录并取得独占写入锁。
     *
     * <p>目录的父路径应是组合根指定的应用数据位置。已有目录必须符合
     * 当前用户所有及仅允许所有者访问的规则。</p>
     *
     * @param configuredDirectory 配置的凭据目录
     * @return 持有目录独占锁的生命周期对象
     * @throws NullPointerException          当目录为 {@code null} 时抛出
     * @throws IllegalArgumentException      当目录没有父路径时抛出
     * @throws IOException                   当目录、权限或锁文件无法访问时抛出
     * @throws IllegalStateException         当目录已被另一实例使用时抛出
     * @throws UnsupportedOperationException 当文件系统不支持所需权限时抛出
     */
    public static LinkSshCredentialDirectory open(Path configuredDirectory)
        throws IOException {

        Objects.requireNonNull(
            configuredDirectory, "Credential directory must not be null"
        );

        Path normalized = configuredDirectory.toAbsolutePath().normalize();
        Path parent = normalized.getParent();

        if (parent == null) {
            throw new IllegalArgumentException(
                "Credential directory must have a parent"
            );
        }

        Files.createDirectories(parent);

        if (!Files.getFileStore(parent).supportsFileAttributeView("acl")) {
            throw new UnsupportedOperationException(
                "Credential directory requires ACL support"
            );
        }

        UserPrincipal currentUser = normalized.getFileSystem()
            .getUserPrincipalLookupService()
            .lookupPrincipalByName(System.getProperty("user.name"));

        try {
            Files.createDirectory(
                normalized, ownerPermissions(currentUser, true)
            );
        } catch (FileAlreadyExistsException exception) {
            // 已存在的目录交给后续类型、所有者和权限检查。
        }

        verifyDirectory(normalized, currentUser);
        Path directory = normalized.toRealPath();
        Path lockPath = directory.resolve(LOCK_FILE_NAME);
        verifyLockFileIfPresent(lockPath);

        FileChannel channel = FileChannel.open(
            lockPath,
            Set.of(
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            ),
            ownerPermissions(currentUser, false)
        );

        try {
            FileLock lock = channel.tryLock();

            if (lock == null) {
                throw new IllegalStateException(
                    "Credential directory is already in use"
                );
            }

            return new LinkSshCredentialDirectory(directory, channel, lock);
        } catch (IOException | RuntimeException exception) {
            try {
                channel.close();
            } catch (IOException closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }
    }

    /**
     * 返回受生命周期锁保护的凭据目录。
     *
     * @return 已规范化的真实目录
     * @throws IllegalStateException 当生命周期对象已关闭时抛出
     */
    public synchronized Path directory() {
        if (!lock.isValid()) {
            throw new IllegalStateException(
                "Credential directory has already been closed"
            );
        }
        return directory;
    }

    /**
     * 关闭文件通道并释放其独占锁。
     *
     * <p>允许重复关闭。保留锁文件，确保所有实例始终锁定同一文件。</p>
     *
     * @throws IOException 当文件通道关闭失败时抛出
     */
    @Override
    public synchronized void close() throws IOException {
        channel.close();
    }

    private static void verifyDirectory(
        Path directory,
        UserPrincipal currentUser
    ) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
            directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS
        );

        if (!attributes.isDirectory()) {
            throw new IOException(
                "Credential directory must be a regular directory"
            );
        }

        AclFileAttributeView view = Files.getFileAttributeView(
            directory, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS
        );

        if (view == null || !view.getOwner().equals(currentUser)) {
            throw new IOException(
                "Credential directory owner is invalid"
            );
        }

        boolean ownerAllowed = false;

        for (AclEntry entry : view.getAcl()) {
            if (entry.type() == AclEntryType.ALLOW) {
                if (!entry.principal().equals(currentUser)) {
                    throw new IOException(
                        "Credential directory permissions are too broad"
                    );
                }
                ownerAllowed = true;
            }
        }

        if (!ownerAllowed) {
            throw new IOException(
                "Credential directory has no owner access"
            );
        }
    }

    private static void verifyLockFileIfPresent(Path lockPath)
        throws IOException {

        try {
            BasicFileAttributes attributes = Files.readAttributes(
                lockPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS
            );

            if (!attributes.isRegularFile()) {
                throw new IOException(
                    "Credential lock must be a regular file"
                );
            }
        } catch (NoSuchFileException exception) {
            // 首次启动时由 FileChannel 创建。
        }
    }

    private static FileAttribute<List<AclEntry>> ownerPermissions(
        UserPrincipal owner,
        boolean directory
    ) {
        AclEntry.Builder builder = AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(owner)
            .setPermissions(EnumSet.allOf(AclEntryPermission.class));

        if (directory) {
            builder.setFlags(
                AclEntryFlag.FILE_INHERIT,
                AclEntryFlag.DIRECTORY_INHERIT
            );
        }

        List<AclEntry> entries = List.of(builder.build());

        return new FileAttribute<>() {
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
}
