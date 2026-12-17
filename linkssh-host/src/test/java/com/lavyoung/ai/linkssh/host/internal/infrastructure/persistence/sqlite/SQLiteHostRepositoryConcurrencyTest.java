package com.lavyoung.ai.linkssh.host.internal.infrastructure.persistence.sqlite;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import com.lavyoung.ai.linkssh.host.internal.domain.HostKeyTrust;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 使用真实 SQLite 文件验证主机 Repository 的并发写入和写锁恢复行为。
 *
 * <p>测试采用与运行时一致的 WAL、外键校验和忙等待参数。锁超时测试会缩短
 * 等待时间，使失败路径保持快速且可重复。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SQLiteHostRepositoryConcurrencyTest {

    private static final int CONCURRENT_HOST_COUNT = 12;
    private static final int NORMAL_BUSY_TIMEOUT_MILLISECONDS = 5_000;
    private static final int FAILURE_BUSY_TIMEOUT_MILLISECONDS = 100;
    private static final SshHostKeyFingerprint FINGERPRINT = new SshHostKeyFingerprint(
        "SHA256:AbCdEf0123456789012345678901234567890123456"
    );

    @TempDir
    private Path temporaryDirectory;

    @Test
    void shouldPersistEveryHostWhenIndependentWritesStartConcurrently() throws Exception {
        SQLiteDataSource dataSource = createDataSource(
            "concurrent-hosts.db",
            NORMAL_BUSY_TIMEOUT_MILLISECONDS
        );
        migrate(dataSource);
        SQLiteHostRepository repository = new SQLiteHostRepository(dataSource);
        List<Host> hosts = createHosts(CONCURRENT_HOST_COUNT);
        CountDownLatch ready = new CountDownLatch(CONCURRENT_HOST_COUNT);
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Void>> writes = new ArrayList<>();
            for (Host host : hosts) {
                writes.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    repository.save(host);
                    return null;
                }));
            }

            boolean allWritesReady = ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            assertTrue(allWritesReady);
            for (Future<Void> write : writes) {
                write.get(10, TimeUnit.SECONDS);
            }
        } finally {
            start.countDown();
        }

        List<Host> restoredHosts = repository.findAll();
        assertEquals(CONCURRENT_HOST_COUNT, restoredHosts.size());
        for (Host host : hosts) {
            assertTrue(repository.findById(host.id()).isPresent());
        }
    }

    @Test
    void shouldRecoverAfterWriteLockTimeout() throws SQLException {
        SQLiteDataSource dataSource = createDataSource(
            "locked-hosts.db",
            FAILURE_BUSY_TIMEOUT_MILLISECONDS
        );
        migrate(dataSource);
        SQLiteHostRepository repository = new SQLiteHostRepository(dataSource);
        Host host = createHost("Recovery Server");

        try (
            Connection lockingConnection = dataSource.getConnection();
            Statement lockingStatement = lockingConnection.createStatement()
        ) {
            lockingStatement.execute("BEGIN IMMEDIATE");
            try {
                assertThrows(DataAccessException.class, () -> repository.save(host));
            } finally {
                lockingStatement.execute("ROLLBACK");
            }
        }

        assertFalse(repository.findById(host.id()).isPresent());

        repository.save(host);

        assertTrue(repository.findById(host.id()).isPresent());
        assertEquals(1, repository.findAll().size());
    }

    private SQLiteDataSource createDataSource(String fileName, int busyTimeoutMilliseconds) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(busyTimeoutMilliseconds);
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);

        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl(databaseUrl(fileName));
        return dataSource;
    }

    private void migrate(SQLiteDataSource dataSource) {
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate();
    }

    private List<Host> createHosts(int count) {
        List<Host> hosts = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            hosts.add(createHost("Concurrent Server " + index));
        }
        return List.copyOf(hosts);
    }

    private Host createHost(String displayName) {
        return Host.reconstitute(com.lavyoung.ai.linkssh.host.HostId.newId(), displayName, new SshEndpoint("server.example.com", 22, "deploy"), new CredentialReference(UUID.randomUUID()), HostKeyTrust.confirmedFor(new SshEndpoint("server.example.com", 22, "deploy"), "ssh-ed25519", FINGERPRINT));
    }

    private String databaseUrl(String fileName) {
        String databasePath = temporaryDirectory.resolve(fileName)
            .toAbsolutePath()
            .toString()
            .replace('\\', '/');
        return "jdbc:sqlite:" + databasePath;
    }
}
