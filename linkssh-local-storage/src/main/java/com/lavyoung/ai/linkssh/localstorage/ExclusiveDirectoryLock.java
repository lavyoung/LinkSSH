package com.lavyoung.ai.linkssh.localstorage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.Set;

/**
 * 在受限本地目录中持有一个独占写入者锁。
 *
 * <p>所有协作实例使用固定锁文件。关闭后保留锁文件，
 * 后续实例继续锁定同一文件。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class ExclusiveDirectoryLock implements AutoCloseable {

    /**
     * 所有协作实例共享的锁文件名。
     */
    private static final String LOCK_FILE_NAME = ".writer.lock";

    /**
     * 受独占锁保护的真实目录。
     */
    private final Path directory;

    /**
     * 持有锁文件的通道。
     */
    private final FileChannel channel;

    /**
     * 当前生命周期持有的独占锁。
     */
    private final FileLock lock;

    private ExclusiveDirectoryLock(Path directory, FileChannel channel, FileLock lock) {
        this.directory = directory;
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * 验证目录并尝试取得独占锁。
     *
     * @param configuredDirectory 已准备的受限目录
     * @return 持有独占锁的资源对象
     * @throws NullPointerException                           当目录为 {@code null} 时抛出
     * @throws IOException                                    当目录、锁文件或锁定操作失败时抛出
     * @throws IllegalStateException                          当其他进程已持有锁时抛出
     * @throws java.nio.channels.OverlappingFileLockException 当当前 JVM 已持有重叠锁时抛出
     * @throws UnsupportedOperationException                  当所需文件权限不受支持时抛出
     */
    public static ExclusiveDirectoryLock acquire(Path configuredDirectory) throws IOException {
        Objects.requireNonNull(configuredDirectory, "Directory must not be null");

        OwnerOnlyFileAccess.verifyDirectory(configuredDirectory);
        Path directory = configuredDirectory.toRealPath();
        Path lockPath = directory.resolve(LOCK_FILE_NAME);
        verifyLockFileIfPresent(lockPath);

        FileChannel channel = FileChannel.open(lockPath, Set.of(StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
            OwnerOnlyFileAccess.fileAttributes(directory));

        try {
            FileLock locked = channel.tryLock();
            if (locked == null) {
                throw new IllegalStateException("Directory is already in use");
            }
            return new ExclusiveDirectoryLock(directory, channel, locked);
        } catch (IOException | RuntimeException | Error t) {
            try {
                channel.close();
            } catch (IOException e) {
                t.addSuppressed(e);
            }
            throw t;
        }
    }

    /**
     * 返回当前锁保护的目录。
     *
     * @return 已解析的真实目录
     * @throws IllegalStateException 当锁已失效或资源已关闭时抛出
     */
    public synchronized Path directory() {
        if (!lock.isValid()) {
            throw new IllegalStateException("Directory lock has already been closed");
        }
        return this.directory;
    }

    /**
     * 关闭通道并释放独占锁，允许重复调用。
     *
     * @throws IOException 当通道关闭失败时抛出
     */
    @Override
    public synchronized void close() throws IOException {
        channel.close();
    }

    private static void verifyLockFileIfPresent(Path lockPath) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(lockPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) {
                throw new IOException("Directory lock must be a regular file");
            }
        } catch (NoSuchFileException exception) {
            // 首次取得锁时由 FileChannel 创建文件。
        }
    }
}
