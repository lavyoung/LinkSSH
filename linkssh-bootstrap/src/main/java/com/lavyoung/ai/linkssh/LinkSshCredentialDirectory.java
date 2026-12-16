package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.localstorage.ExclusiveDirectoryLock;
import com.lavyoung.ai.linkssh.localstorage.OwnerOnlyFileAccess;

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
     * 应用运行期间持有的凭据目录独占锁。
     */
    private final ExclusiveDirectoryLock directoryLock;

    private LinkSshCredentialDirectory(ExclusiveDirectoryLock directoryLock) {
        this.directoryLock = directoryLock;
    }

    /**
     * 准备当前用户专用的凭据目录并取得独占锁。
     *
     * <p>已有目录只验证所有者和权限，不自动修复。
     * 目录已被占用时立即失败。</p>
     *
     * @param configuredDirectory 组合根指定的凭据目录
     * @return 持有独占锁的目录生命周期对象
     * @throws NullPointerException                           当目录为 {@code null} 时抛出
     * @throws IllegalArgumentException                       当目录没有父路径时抛出
     * @throws IOException                                    当目录创建、权限检查或锁定失败时抛出
     * @throws IllegalStateException                          当其他进程已持有目录锁时抛出
     * @throws java.nio.channels.OverlappingFileLockException 当当前 JVM 已持有目录锁时抛出
     * @throws UnsupportedOperationException                  当文件系统不支持所需权限时抛出
     */
    public static LinkSshCredentialDirectory open(Path configuredDirectory) throws IOException {
        Path directory = OwnerOnlyFileAccess.createDirectory(configuredDirectory);
        ExclusiveDirectoryLock lock = ExclusiveDirectoryLock.acquire(directory);
        return new LinkSshCredentialDirectory(lock);
    }

    /**
     * 返回受生命周期锁保护的凭据目录。
     *
     * @return 已验证的真实目录路径
     * @throws IllegalStateException 当锁已失效或生命周期对象已关闭时抛出
     */
    public Path directory() {
        return directoryLock.directory();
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
        directoryLock.close();
    }
}
