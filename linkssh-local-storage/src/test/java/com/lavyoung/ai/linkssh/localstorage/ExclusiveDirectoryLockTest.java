package com.lavyoung.ai.linkssh.localstorage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 在真实目录与独立 JVM 上验证锁生命周期和竞争失败行为。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class ExclusiveDirectoryLockTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void shouldReleaseLockOnCloseAndRetainLockFile() throws IOException {
        Path directory = OwnerOnlyFileAccess.createDirectory(temporaryDirectory.resolve("private"));
        ExclusiveDirectoryLock first = ExclusiveDirectoryLock.acquire(directory);
        assertEquals(directory, first.directory());
        first.close();
        first.close();
        assertThrows(IllegalStateException.class, first::directory);
        assertTrue(Files.isRegularFile(directory.resolve(".writer.lock")));
        try (var next = ExclusiveDirectoryLock.acquire(directory)) {
            assertEquals(directory, next.directory());
        }
    }

    @Test
    void shouldRejectSameJvmOverlapAndLeaveOriginalLockUsable() throws IOException {
        Path directory = OwnerOnlyFileAccess.createDirectory(temporaryDirectory.resolve("private"));
        try (var first = ExclusiveDirectoryLock.acquire(directory)) {
            assertThrows(java.nio.channels.OverlappingFileLockException.class,
                () -> ExclusiveDirectoryLock.acquire(directory));
            assertEquals(directory, first.directory());
        }
        try (var next = ExclusiveDirectoryLock.acquire(directory)) {
            assertEquals(directory, next.directory());
        }
    }

    @Test
    void shouldRejectDirectoryInPlaceOfLockFile() throws IOException {
        Path directory = OwnerOnlyFileAccess.createDirectory(temporaryDirectory.resolve("private"));
        Files.createDirectory(directory.resolve(".writer.lock"));
        assertThrows(IOException.class, () -> ExclusiveDirectoryLock.acquire(directory));
    }

    @Test
    void shouldRejectOtherProcessWithoutWaitingForItsRelease() throws Exception {
        Path directory = OwnerOnlyFileAccess.createDirectory(temporaryDirectory.resolve("private"));
        String executable = Path.of(System.getProperty("java.home"), "bin",
            System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process holder = new ProcessBuilder(executable, "-cp", classpath,
            LockHolder.class.getName(), directory.toString())
            .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        FutureTask<Boolean> contender = null;
        Thread contenderThread = null;
        try {
            FutureTask<String> ready = new FutureTask<>(() -> holder.inputReader().readLine());
            Thread.ofPlatform().daemon().start(ready);
            assertEquals("LOCKED", ready.get(10, TimeUnit.SECONDS));

            contender = new FutureTask<>(() -> {
                try (var acquired = ExclusiveDirectoryLock.acquire(directory)) {
                    return false;
                } catch (IllegalStateException expected) {
                    return true;
                }
            });
            contenderThread = Thread.ofPlatform().daemon().start(contender);
            try {
                assertTrue(contender.get(2, TimeUnit.SECONDS),
                    "A competing process must not acquire the held directory lock");
            } catch (TimeoutException exception) {
                fail("Directory acquisition waited for another process; use tryLock instead of lock");
            }
        } finally {
            try {
                holder.getOutputStream().close();
            } finally {
                if (!holder.waitFor(5, TimeUnit.SECONDS)) {
                    holder.destroyForcibly();
                    assertTrue(holder.waitFor(5, TimeUnit.SECONDS), "Lock holder did not terminate");
                }
                if (contenderThread != null) {
                    contenderThread.join(5_000);
                    if (contenderThread.isAlive()) {
                        contenderThread.interrupt();
                        contenderThread.join(5_000);
                    }
                    assertTrue(!contenderThread.isAlive(), "Contender did not terminate");
                }
            }
        }
        assertEquals(0, holder.exitValue());
        try (var next = ExclusiveDirectoryLock.acquire(directory)) {
            assertEquals(directory, next.directory());
        }
    }

    /** 独立进程持锁探针，标准输入关闭后释放锁并退出。 */
    public static final class LockHolder {
        /**
         * 锁定测试目录，并等待父进程完成竞争验证。
         *
         * @param args 测试目录路径
         * @throws IOException 当文件操作失败时抛出
         */
        public static void main(String[] args) throws IOException {
            try (var lock = ExclusiveDirectoryLock.acquire(Path.of(args[0]))) {
                System.out.println("LOCKED");
                System.out.flush();
                System.in.read();
            }
        }
    }
}
