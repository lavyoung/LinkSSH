package com.lavyoung.ai.linkssh.host.internal.infrastructure.persistence.sqlite;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证 Host 上下文的 SQLite 迁移脚本及其数据库约束。
 *
 * <p>测试使用临时数据库文件执行真实 Flyway 迁移，确保桌面本地模式能够从空库
 * 建立主机表，同时避免凭据正文和瞬时 SSH 会话状态进入持久化结构。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class HostMigrationTest {

    private static final String FINGERPRINT =
            "SHA256:AbCdEf0123456789012345678901234567890123456";

    private static final String INSERT_HOST = """
            INSERT INTO hosts (
                id,
                display_name,
                hostname,
                port,
                username,
                credential_reference,
                host_key_algorithm,
                host_key_fingerprint
            ) VALUES (?, ?, ?, ?, ?, ?, 'ssh-ed25519', ?)
            """;

    @TempDir
    private Path temporaryDirectory;

    @Test
    void shouldApplyMigrationOnceAndThenRemainUpToDate() {
        String databaseUrl = databaseUrl("repeatable-migration.db");

        MigrateResult firstMigration = migrate(databaseUrl);
        MigrateResult secondMigration = migrate(databaseUrl);

        assertAll(
                () -> assertEquals(1, firstMigration.migrationsExecuted),
                () -> assertEquals(0, secondMigration.migrationsExecuted)
        );
    }

    @Test
    void shouldCreateOnlyNonSensitiveHostColumns() throws SQLException {
        String databaseUrl = databaseUrl("host-columns.db");
        migrate(databaseUrl);

        Set<String> columns = new LinkedHashSet<>();
        try (
                Connection connection = DriverManager.getConnection(databaseUrl);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("PRAGMA table_info(hosts)")
        ) {
            while (resultSet.next()) {
                columns.add(resultSet.getString("name"));
            }
        }

        assertEquals(
                Set.of(
                        "id",
                        "display_name",
                        "hostname",
                        "port",
                        "username",
                        "credential_reference",
                        "host_key_algorithm",
                        "host_key_fingerprint"
                ),
                columns
        );
    }

    @Test
    void shouldAcceptValidHostConfiguration() throws SQLException {
        String databaseUrl = databaseUrl("valid-host.db");
        migrate(databaseUrl);

        insertHost(
                databaseUrl,
                UUID.randomUUID().toString(),
                "Production Server",
                "server.example.com",
                22,
                "deploy",
                UUID.randomUUID().toString(),
                FINGERPRINT
        );

        try (
                Connection connection = DriverManager.getConnection(databaseUrl);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM hosts")
        ) {
            assertEquals(1, resultSet.getInt(1));
        }
    }

    @Test
    void shouldRejectBlankRequiredText() {
        String databaseUrl = databaseUrl("blank-text.db");
        migrate(databaseUrl);

        assertThrows(
                SQLException.class,
                () -> insertHost(
                        databaseUrl,
                        UUID.randomUUID().toString(),
                        "   ",
                        "server.example.com",
                        22,
                        "deploy",
                        UUID.randomUUID().toString(),
                        FINGERPRINT
                )
        );
    }

    @Test
    void shouldRejectPortOutsideSshRange() {
        String databaseUrl = databaseUrl("invalid-port.db");
        migrate(databaseUrl);

        assertAll(
                () -> assertThrows(
                        SQLException.class,
                        () -> insertHost(
                                databaseUrl,
                                UUID.randomUUID().toString(),
                                "Production Server",
                                "server.example.com",
                                0,
                                "deploy",
                                UUID.randomUUID().toString(),
                                FINGERPRINT
                        )
                ),
                () -> assertThrows(
                        SQLException.class,
                        () -> insertHost(
                                databaseUrl,
                                UUID.randomUUID().toString(),
                                "Production Server",
                                "server.example.com",
                                65_536,
                                "deploy",
                                UUID.randomUUID().toString(),
                                FINGERPRINT
                        )
                )
        );
    }

    @Test
    void shouldRejectMalformedIdentifiersAndFingerprint() {
        String databaseUrl = databaseUrl("invalid-identifiers.db");
        migrate(databaseUrl);

        assertAll(
                () -> assertThrows(
                        SQLException.class,
                        () -> insertHost(
                                databaseUrl,
                                "invalid-host-id",
                                "Production Server",
                                "server.example.com",
                                22,
                                "deploy",
                                UUID.randomUUID().toString(),
                                FINGERPRINT
                        )
                ),
                () -> assertThrows(
                        SQLException.class,
                        () -> insertHost(
                                databaseUrl,
                                UUID.randomUUID().toString(),
                                "Production Server",
                                "server.example.com",
                                22,
                                "deploy",
                                "invalid-credential-reference",
                                FINGERPRINT
                        )
                ),
                () -> assertThrows(
                        SQLException.class,
                        () -> insertHost(
                                databaseUrl,
                                UUID.randomUUID().toString(),
                                "Production Server",
                                "server.example.com",
                                22,
                                "deploy",
                                UUID.randomUUID().toString(),
                                "MD5:invalid"
                        )
                )
        );
    }

    @Test
    void shouldRejectTextStoredInIntegerPortColumn() throws SQLException {
        String databaseUrl = databaseUrl("strict-port-type.db");
        migrate(databaseUrl);

        try (
                Connection connection = DriverManager.getConnection(databaseUrl);
                PreparedStatement statement = connection.prepareStatement(INSERT_HOST)
        ) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, "Production Server");
            statement.setString(3, "server.example.com");
            statement.setString(4, "not-a-number");
            statement.setString(5, "deploy");
            statement.setString(6, UUID.randomUUID().toString());
            statement.setString(7, FINGERPRINT);

            assertThrows(SQLException.class, statement::executeUpdate);
        }
    }

    @Test
    void shouldAllowOfflineRowsButRejectPartialTrustAtDatabaseBoundary() throws SQLException {
        String url = databaseUrl("offline-and-trust.db");
        migrate(url);
        try (Connection connection = DriverManager.getConnection(url);
             Statement statement = connection.createStatement()) {
            String id = UUID.randomUUID().toString();
            statement.executeUpdate("INSERT INTO hosts (id, display_name, hostname, port, username) VALUES ('"
                + id + "', 'Offline', 'offline.invalid', 22, 'deploy')");
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                "UPDATE hosts SET host_key_algorithm = 'ssh-ed25519' WHERE id = '" + id + "'"));
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                "UPDATE hosts SET host_key_fingerprint = '" + FINGERPRINT + "' WHERE id = '" + id + "'"));
            statement.executeUpdate("UPDATE hosts SET host_key_algorithm = 'ssh-ed25519', "
                + "host_key_fingerprint = '" + FINGERPRINT + "' WHERE id = '" + id + "'");
        }
    }

    private MigrateResult migrate(String databaseUrl) {
        return Flyway.configure()
                .dataSource(databaseUrl, null, null)
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    private String databaseUrl(String fileName) {
        String databasePath = temporaryDirectory.resolve(fileName)
                .toAbsolutePath()
                .toString()
                .replace('\\', '/');
        return "jdbc:sqlite:" + databasePath;
    }

    private void insertHost(
            String databaseUrl,
            String hostId,
            String displayName,
            String hostname,
            int port,
            String username,
            String credentialReference,
            String fingerprint
    ) throws SQLException {
        try (
                Connection connection = DriverManager.getConnection(databaseUrl);
                PreparedStatement statement = connection.prepareStatement(INSERT_HOST)
        ) {
            statement.setString(1, hostId);
            statement.setString(2, displayName);
            statement.setString(3, hostname);
            statement.setInt(4, port);
            statement.setString(5, username);
            statement.setString(6, credentialReference);
            statement.setString(7, fingerprint);
            statement.executeUpdate();
        }
    }
}
