package com.lavyoung.ai.linkssh.host.internal.infrastructure.persistence.sqlite;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import com.lavyoung.ai.linkssh.host.internal.domain.HostKeyTrust;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 使用真实 SQLite 数据库验证 {@link SQLiteHostRepository} 的聚合持久化行为。
 *
 * <p>每个测试使用独立的临时数据库并执行正式 Flyway 迁移，确保 Repository
 * Adapter、迁移脚本和 Host 聚合恢复逻辑能够协同工作。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SQLiteHostRepositoryTest {

    private static final SshHostKeyFingerprint FINGERPRINT =
            new SshHostKeyFingerprint(
                    "SHA256:AbCdEf0123456789012345678901234567890123456"
            );

    @TempDir
    private Path temporaryDirectory;

    private DataSource dataSource;
    private SQLiteHostRepository repository;

    @BeforeEach
    void setUp() {
        SQLiteDataSource sqliteDataSource = new SQLiteDataSource();
        sqliteDataSource.setUrl(databaseUrl("host-repository.db"));

        Flyway.configure()
                .dataSource(sqliteDataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        dataSource = sqliteDataSource;
        repository = new SQLiteHostRepository(sqliteDataSource);
    }

    @Test
    void shouldRejectNullDataSource() {
        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> new SQLiteHostRepository(null)
        );

        assertEquals("Data source must not be null", exception.getMessage());
    }

    @Test
    void shouldSaveAndRestoreHost() {
        Host host = createHost("Production Server");

        repository.save(host);
        Optional<Host> result = repository.findById(host.id());

        assertTrue(result.isPresent());
        Host restoredHost = result.orElseThrow();
        assertAll(
                () -> assertNotSame(host, restoredHost),
                () -> assertHost(
                        restoredHost,
                        host.id(),
                        "Production Server",
                        "server.example.com",
                        22,
                        "deploy",
                        host.connectionTargetIfReady().orElseThrow().credentialReference(),
                        FINGERPRINT
                )
        );
    }

    @Test
    void shouldUpdateEveryMutableFieldWithoutInsertingDuplicate() throws SQLException {
        Host host = createHost("Production Server");
        repository.save(host);
        CredentialReference updatedCredentialReference =
                new CredentialReference(UUID.randomUUID());
        SshHostKeyFingerprint updatedFingerprint = new SshHostKeyFingerprint(
                "SHA256:ZbCdEf0123456789012345678901234567890123456"
        );

        var endpoint = new SshEndpoint("database.example.com", 2222, "database-admin");
        host.updateConfiguration("Database Server", endpoint);
        host.associateCredential(updatedCredentialReference);
        host.trustHostKey(HostKeyTrust.confirmedFor(
            endpoint, "ssh-ed25519", updatedFingerprint
        ));
        repository.save(host);

        Host restoredHost = repository.findById(host.id()).orElseThrow();
        assertAll(
                () -> assertEquals(1, countHostRows()),
                () -> assertHost(
                        restoredHost,
                        host.id(),
                        "Database Server",
                        "database.example.com",
                        2222,
                        "database-admin",
                        updatedCredentialReference,
                        updatedFingerprint
                )
        );
    }

    @Test
    void shouldReturnEmptyWhenHostDoesNotExist() {
        Optional<Host> result = repository.findById(HostId.newId());

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldReturnAllRestoredHostsAsImmutableList() {
        Host first = createHost("First Server");
        Host second = createHost("Second Server");
        repository.save(first);
        repository.save(second);

        List<Host> result = repository.findAll();

        assertAll(
                () -> assertEquals(2, result.size()),
                () -> assertTrue(result.contains(first)),
                () -> assertTrue(result.contains(second)),
                () -> assertNotSame(first, findById(result, first.id())),
                () -> assertNotSame(second, findById(result, second.id())),
                () -> assertThrows(
                        UnsupportedOperationException.class,
                        () -> result.add(createHost("Third Server"))
                )
        );
    }

    @Test
    void shouldReturnEmptyListWhenNoHostsExist() {
        List<Host> result = repository.findAll();

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldRejectNullHostWithoutWritingData() throws SQLException {
        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> repository.save(null)
        );

        assertAll(
                () -> assertEquals("Host must not be null", exception.getMessage()),
                () -> assertEquals(0, countHostRows())
        );
    }

    @Test
    void shouldRejectNullHostId() {
        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> repository.findById(null)
        );

        assertAll(
                () -> assertEquals("Host id must not be null", exception.getMessage()),
                () -> assertFalse(repository.findAll().iterator().hasNext())
        );
    }

    @Test
    void shouldDeleteOnlySelectedHostAndKeepOtherHostWithSharedCredential() throws SQLException {
        Host first = createHost("First Server");
        var target = first.connectionTargetIfReady().orElseThrow();
        Host second = Host.reconstitute(com.lavyoung.ai.linkssh.host.HostId.newId(), "Second Server", new SshEndpoint(target.hostname(), target.port(), target.username()), target.credentialReference(), HostKeyTrust.confirmedFor(new SshEndpoint(target.hostname(), target.port(), target.username()), "ssh-ed25519", target.expectedHostKeyFingerprint()));
        repository.save(first);
        repository.save(second);

        assertTrue(repository.deleteById(first.id()));
        assertTrue(repository.findById(first.id()).isEmpty());
        assertFalse(repository.deleteById(first.id()));
        assertEquals(1, countHostRows());
        assertEquals(target.credentialReference(),
            repository.findById(second.id()).orElseThrow().connectionTargetIfReady().orElseThrow().credentialReference());
        assertTrue(new SQLiteHostRepository(dataSource).findById(first.id()).isEmpty());
    }

    @Test
    void shouldReturnFalseForUnknownDeleteIdWithoutRemovingAnyHost() throws SQLException {
        Host host = createHost("Existing Server");
        repository.save(host);
        assertFalse(repository.deleteById(HostId.newId()));
        assertEquals(1, countHostRows());
        assertTrue(repository.findById(host.id()).isPresent());
    }

    @Test
    void shouldRejectNullDeleteIdWithoutRemovingAnyHost() throws SQLException {
        Host host = createHost("Existing Server");
        repository.save(host);
        assertThrows(NullPointerException.class, () -> repository.deleteById(null));
        assertEquals(1, countHostRows());
    }

    @Test
    void shouldPropagateDatabaseDeleteFailureAndAllowRecovery() throws SQLException {
        Host host = createHost("Existing Server");
        repository.save(host);
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("""
                CREATE TRIGGER reject_host_delete BEFORE DELETE ON hosts
                BEGIN
                    SELECT RAISE(ABORT, 'Simulated deletion failure');
                END
                """);
        }
        try {
            assertThrows(DataAccessException.class, () -> repository.deleteById(host.id()));
            assertTrue(repository.findById(host.id()).isPresent());
            assertEquals(1, countHostRows());
        } finally {
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                statement.execute("DROP TRIGGER reject_host_delete");
            }
        }
        assertTrue(repository.deleteById(host.id()));
        assertTrue(repository.findById(host.id()).isEmpty());
    }

    @Test
    void shouldPersistOfflineConfigurationAndInvalidateTrustOnAddressChange() {
        var endpoint = new SshEndpoint("offline.invalid", 22, "deploy");
        Host host = Host.create("Offline", endpoint);
        repository.save(host);
        Host restored = repository.findById(host.id()).orElseThrow();
        assertEquals(endpoint, restored.endpoint());
        org.junit.jupiter.api.Assertions.assertTrue(restored.credentialReference().isEmpty());
        org.junit.jupiter.api.Assertions.assertTrue(restored.hostKeyTrust().isEmpty());
        restored.trustHostKey(HostKeyTrust.confirmedFor(
            endpoint, "ssh-ed25519", FINGERPRINT));
        repository.save(restored);
        Host trusted = repository.findById(host.id()).orElseThrow();
        assertEquals("ssh-ed25519", trusted.hostKeyTrust().orElseThrow().getKeyAlgorithm());
        trusted.updateConfiguration("Changed", new SshEndpoint("other.invalid", 22, "deploy"));
        repository.save(trusted);
        org.junit.jupiter.api.Assertions.assertTrue(repository.findById(host.id()).orElseThrow().hostKeyTrust().isEmpty());
    }

    @Test
    void shouldRejectIncompleteTrustRowsBeforeReconstituting() {
        for (String[] partial : new String[][] {{"ssh-ed25519", null}, {null, FINGERPRINT.value()}}) {
            var row = new HostRow(UUID.randomUUID().toString(), "Host", "host.invalid", 22, "deploy",
                null, partial[0], partial[1]);
            assertThrows(IllegalArgumentException.class, row::toDomain);
        }
    }

    private Host createHost(String displayName) {
        return Host.reconstitute(com.lavyoung.ai.linkssh.host.HostId.newId(), displayName, new SshEndpoint("server.example.com", 22, "deploy"), new CredentialReference(UUID.randomUUID()), HostKeyTrust.confirmedFor(new SshEndpoint("server.example.com", 22, "deploy"), "ssh-ed25519", FINGERPRINT));
    }

    private Host findById(List<Host> hosts, HostId hostId) {
        return hosts.stream()
                .filter(host -> host.id().equals(hostId))
                .findFirst()
                .orElseThrow();
    }

    private int countHostRows() throws SQLException {
        try (
                Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM hosts")
        ) {
            return resultSet.getInt(1);
        }
    }

    private String databaseUrl(String fileName) {
        String databasePath = temporaryDirectory.resolve(fileName)
                .toAbsolutePath()
                .toString()
                .replace('\\', '/');
        return "jdbc:sqlite:" + databasePath;
    }

    private void assertHost(
            Host host,
            HostId expectedHostId,
            String expectedDisplayName,
            String expectedHostname,
            int expectedPort,
            String expectedUsername,
            CredentialReference expectedCredentialReference,
            SshHostKeyFingerprint expectedFingerprint
    ) {
        SshConnectionTarget target = host.connectionTargetIfReady().orElseThrow();

        assertAll(
                () -> assertEquals(expectedHostId, host.id()),
                () -> assertEquals(expectedDisplayName, host.displayName().value()),
                () -> assertEquals(expectedHostId, target.hostId()),
                () -> assertEquals(expectedHostname, target.hostname()),
                () -> assertEquals(expectedPort, target.port()),
                () -> assertEquals(expectedUsername, target.username()),
                () -> assertEquals(
                        expectedCredentialReference,
                        target.credentialReference()
                ),
                () -> assertEquals(
                        expectedFingerprint,
                        target.expectedHostKeyFingerprint()
                )
        );
    }
}
