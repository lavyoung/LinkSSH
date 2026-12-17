package com.lavyoung.ai.linkssh.host.internal.infrastructure.persistence.sqlite;

import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.internal.application.port.outbound.HostRepository;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 使用 SQLite 持久化 Host 聚合的 Repository Adapter。
 *
 * <p>适配器只保存主机配置、凭据引用和预期主机指纹，不保存密码、私钥正文
 * 或运行中的 SSH Session。查询数据时通过领域工厂重新执行领域校验，
 * 避免损坏的数据库记录绕过领域不变量。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Repository
public class SQLiteHostRepository implements HostRepository {

    private static final String SAVE_SQL = """
        INSERT INTO hosts (
            id,
            display_name,
            hostname,
            port,
            username,
            credential_reference,
            host_key_algorithm,
            host_key_fingerprint
        ) VALUES (
            :id,
            :displayName,
            :hostname,
            :port,
            :username,
            :credentialReference,
            :hostKeyAlgorithm,
            :hostKeyFingerprint
        )
        ON CONFLICT (id) DO UPDATE SET
            display_name = excluded.display_name,
            hostname = excluded.hostname,
            port = excluded.port,
            username = excluded.username,
            credential_reference = excluded.credential_reference,
            host_key_algorithm = excluded.host_key_algorithm,
            host_key_fingerprint = excluded.host_key_fingerprint
        """;

    private static final String DELETE_BY_ID_SQL = """
        DELETE FROM hosts
        WHERE id = :id
        """;

    private static final String FIND_BY_ID_SQL = """
        SELECT
            id,
            display_name,
            hostname,
            port,
            username,
            credential_reference,
            host_key_algorithm,
            host_key_fingerprint
        FROM hosts
        WHERE id = :id
        """;

    private static final String FIND_ALL_SQL = """
        SELECT
            id,
            display_name,
            hostname,
            port,
            username,
            credential_reference,
            host_key_algorithm,
            host_key_fingerprint
        FROM hosts
        """;

    private static final RowMapper<HostRow> HOST_ROW_MAPPER =
        DataClassRowMapper.newInstance(HostRow.class);

    private final JdbcClient jdbcClient;

    /**
     * 创建 SQLite 主机仓储。
     *
     * @param dataSource SQLite 数据源
     * @throws NullPointerException 当数据源为 {@code null} 时抛出
     */
    public SQLiteHostRepository(DataSource dataSource) {
        this.jdbcClient = JdbcClient.create(
            Objects.requireNonNull(dataSource, "Data source must not be null")
        );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void save(Host host) {
        Objects.requireNonNull(host, "Host must not be null");

        HostRow hostRow = HostRow.fromDomain(host);
        this.jdbcClient.sql(SAVE_SQL)
            .paramSource(hostRow)
            .update();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean deleteById(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");
        return this.jdbcClient.sql(DELETE_BY_ID_SQL).param("id", hostId.value().toString()).update() > 0;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<Host> findById(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");
        return this.jdbcClient.sql(FIND_BY_ID_SQL)
            .param("id", hostId.value().toString())
            .query(HOST_ROW_MAPPER)
            .optional()
            .map(HostRow::toDomain);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Host> findAll() {
        return this.jdbcClient.sql(FIND_ALL_SQL)
            .query(HOST_ROW_MAPPER)
            .list()
            .stream()
            .map(HostRow::toDomain)
            .toList();
    }
}
