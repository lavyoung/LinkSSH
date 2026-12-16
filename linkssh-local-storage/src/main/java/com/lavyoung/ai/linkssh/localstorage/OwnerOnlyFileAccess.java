package com.lavyoung.ai.linkssh.localstorage;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * 提供当前用户专用的本地目录及文件访问规则。
 *
 * <p>POSIX 目录使用 700，文件使用 600。支持 ACL 的文件系统使用
 * 仅允许当前用户访问的权限条目。已有目录只验证，不自动修改权限。</p>
 *
 * <p>调用方负责选择可信的应用父目录。本类检查目标目录本身，
 * 不承诺防御同用户恶意进程对祖先路径的并发替换。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class OwnerOnlyFileAccess {

    private OwnerOnlyFileAccess() {

    }

    /**
     * 创建或验证当前用户专用目录。
     *
     * <p>父目录按常规目录创建，目标目录在创建时设置受限权限。
     * 目标已存在时验证类型、所有者和权限。</p>
     *
     * @param configuredDirectory 应用指定的目标目录
     * @return 已验证的真实目录路径
     * @throws NullPointerException          当目录为 {@code null} 时抛出
     * @throws IllegalArgumentException      当目标没有父目录时抛出
     * @throws IOException                   当创建或验证失败时抛出
     * @throws UnsupportedOperationException 当文件系统不支持所需权限时抛出
     */
    public static Path createDirectory(Path configuredDirectory) throws IOException {
        Objects.requireNonNull(configuredDirectory, "Directory must not be null");

        Path directory = configuredDirectory.toAbsolutePath().normalize();
        Path parent = directory.getParent();

        if (parent == null) {
            throw new IllegalArgumentException("Directory must have a parent");
        }

        Files.createDirectories(parent);

        boolean created = false;
        try {
            Files.createDirectory(directory, attributes(parent, true));
            created = true;
        } catch (FileAlreadyExistsException ex) {
            // 已有路径仍须通过同一套安全检查。
        }

        if (created) {
            Files.setOwner(directory, currentUser(directory));
        }

        verifyDirectory(directory);
        return directory.toRealPath();
    }

    /**
     * 验证目录属于当前用户且仅允许所有者访问。
     *
     * <p>末级符号链接和非目录路径均被拒绝。</p>
     *
     * @param directory 需要验证的目录
     * @throws NullPointerException          当目录为 {@code null} 时抛出
     * @throws IOException                   当类型、所有者、权限或访问检查失败时抛出
     * @throws UnsupportedOperationException 当文件系统不支持所需权限时抛出
     */
    public static void verifyDirectory(Path directory) throws IOException {
        Objects.requireNonNull(directory, "Directory must not be null");

        BasicFileAttributes basic = Files.readAttributes(directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);

        if (!basic.isDirectory()) {
            throw new IOException("Restricted path must be a directory");
        }

        UserPrincipal currentUser = currentUser(directory);
        PosixFileAttributeView posix = Files.getFileAttributeView(directory, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);

        if (posix != null) {
            var permissions = posix.readAttributes();
            if (!permissions.owner().equals(currentUser) || !permissions.permissions().equals(
                PosixFilePermissions.fromString("rwx------")
            )) {
                throw accessDenied();
            }
            return;
        }

        AclFileAttributeView acl = Files.getFileAttributeView(directory, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);

        if (acl == null) {
            throw unsupportedPermissions();
        }

        if (!acl.getOwner().equals(currentUser)) {
            throw accessDenied();
        }

        boolean ownerAllowed = false;

        for (AclEntry entry : acl.getAcl()) {
            if (entry.type() == AclEntryType.ALLOW) {
                if (!entry.principal().equals(currentUser)) {
                    throw accessDenied();
                }
                ownerAllowed = true;
            }
        }

        if (!ownerAllowed) {
            throw accessDenied();
        }

    }

    /**
     * 在受限目录中创建同样受限的临时文件。
     *
     * @param directory 已准备的应用目录
     * @param prefix    临时文件名前缀
     * @param suffix    临时文件名后缀
     * @return 新创建的临时文件
     * @throws NullPointerException          当目录为 {@code null} 时抛出
     * @throws IOException                   当目录验证或文件创建失败时抛出
     * @throws UnsupportedOperationException 当文件系统不支持所需权限时抛出
     */
    public static Path createTempFile(Path directory, String prefix, String suffix) throws IOException {
        verifyDirectory(directory);
        return Files.createTempFile(directory, prefix, suffix, attributes(directory, false));
    }

    /**
     * 返回用于原子创建所有者专用文件的属性。
     *
     * <p>供锁文件等调用方传给 FileChannel.open 或 Files.createFile。</p>
     *
     * @param directory 文件所属的受限目录
     * @return POSIX 或 ACL 文件创建属性
     * @throws NullPointerException          当目录为 {@code null} 时抛出
     * @throws IOException                   当目录或权限读取失败时抛出
     * @throws UnsupportedOperationException 当文件系统不支持所需权限时抛出
     */
    public static FileAttribute<?> fileAttributes(Path directory) throws IOException {
        verifyDirectory(directory);
        return attributes(directory, false);
    }

    private static FileAttribute<?> attributes(Path context, boolean directory) throws IOException {
        var store = Files.getFileStore(context);

        if (store.supportsFileAttributeView("posix")) {
            return PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString(
                    directory ? "rwx------" : "rw-------"
                )
            );
        }

        if (!store.supportsFileAttributeView("acl")) {
            throw unsupportedPermissions();
        }

        AclEntry.Builder builder = AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(currentUser(context))
            .setPermissions(EnumSet.allOf(AclEntryPermission.class));

        if (directory) {
            builder.setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
        }

        List<AclEntry> entries = List.of(builder.build());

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

    private static UserPrincipal currentUser(Path context) throws IOException {
        return context.getFileSystem()
            .getUserPrincipalLookupService()
            .lookupPrincipalByName(System.getProperty("user.name"));
    }

    private static AccessDeniedException accessDenied() {
        return new AccessDeniedException("Restricted directory", null, "Directory ownership or permissions are invalid");
    }

    private static UnsupportedOperationException unsupportedPermissions() {
        return new UnsupportedOperationException("Owner-only file permissions are not supported");
    }
}
