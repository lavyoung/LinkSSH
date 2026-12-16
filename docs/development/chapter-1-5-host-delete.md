# 第 1-5 节教程：补齐主机配置删除链路

本文对应原教程《连接 SSH 简单领域设计》中连接配置 CRUD 的删除能力。
本步生产代码已由用户手写完成，Host 模块 90 个测试通过。本文保留完整参考代码；
实际教学在对话中逐步讲解，文档不替代手把手教学。

## 目标与边界

现有 HostManagement 已提供创建、更新、单个查询和列表查询，本步补上删除。
四个文件围绕同一个 Host 配置聚合修改，不新增服务、模块、表或迁移。

```text
入站调用方（第 1-6 节再接入）
    → HostManagement.delete(hostId)
    → HostApplicationService（写事务）
    → HostRepository.deleteById(hostId)
    → SQLiteHostRepository（参数化 DELETE）
    → true / false 返回调用方
```

- hostId 是配置记录的稳定标识，不是运行中的 SSH 会话标识。
- 第一次实际删除返回 true，再次删除或原本不存在返回 false，重复操作无额外副作用。
- 删除仅移除主机配置，不隐式操作可能被其他主机共享的凭据，不隐式关闭运行中的会话。
- Objects.requireNonNull 在边界拒绝缺失标识，不能把 null 当作“配置不存在”。
- 应用服务已有类级只读事务，delete 必须用方法级 @Transactional 覆盖为写事务。
- SQL 只执行一次 DELETE，并根据受影响行数返回结果，避免“先查存在、再删”的竞争窗口。
- :id 使用命名参数绑定，主机标识不拼接到 SQL。
- Repository 不额外开启事务，领域层无需为了简单删除增加行为或删除状态。

## 手写顺序

按下列顺序修改四个已有文件，四个文件完成后统一编译。每节均提供完整替换内容，
可先用 IDE 对照差异，再手写新增部分，保留文件原有编码。

## 1. 公开主机管理门面

文件：`linkssh-host/src/main/java/com/lavyoung/ai/linkssh/host/HostManagement.java`

新增 delete(HostId) 作为同一门面的一个操作，保留现有 Command 和 Details。返回值表达是否实际删除，调用方不需要依赖数据库异常判断不存在。

```java
package com.lavyoung.ai.linkssh.host;

import java.util.List;
import java.util.Optional;

/**
 * 定义主机配置管理的公开应用门面。
 *
 * <p>该门面聚合同一 Host 聚合、同一持久化边界下的创建、修改和查询能力。
 * 入站适配器只能通过该接口管理主机，不得直接访问内部聚合或 Repository。</p>
 *
 * <p>所有命令和查询结果只保存凭据引用，不保存密码、私钥、Token 或其他凭据正文。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface HostManagement {

    /**
     * 创建并持久化一台新的 SSH 主机。
     *
     * @param command 创建主机所需的完整命令
     * @return 新创建主机的稳定标识
     * @throws NullPointerException     当命令或必需字段为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称或连接参数不合法时抛出
     */
    HostId create(CreateCommand command);

    /**
     * 修改并保存指定主机的完整配置。
     *
     * @param command 修改主机所需的完整命令
     * @return 主机存在并成功保存时返回 {@code true}；不存在时返回 {@code false}
     * @throws NullPointerException     当命令或必需字段为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称或连接参数不合法时抛出
     */
    boolean update(UpdateCommand command);

    /**
     * 幂等删除指定主机的持久化配置。
     *
     * <p>仅删除配置记录，不隐式删除凭据或断开运行中的 SSH 会话。</p>
     *
     * @param hostId 需要删除配置的主机标识
     * @return 实际删除配置时返回 {@code true}；配置不存在时返回 {@code false}
     * @throws NullPointerException 当主机标识为 {@code null} 时抛出
     */
    boolean delete(HostId hostId);

    /**
     * 根据主机标识查询主机详情。
     *
     * @param hostId 需要查询的主机标识
     * @return 对应的主机详情；主机不存在时返回空结果
     * @throws NullPointerException 当主机标识为 {@code null} 时抛出
     */
    Optional<Details> findById(HostId hostId);

    /**
     * 查询当前保存的全部主机详情。
     *
     * <p>没有保存任何主机时返回空集合。返回集合不可修改，结果顺序由
     * Repository 当前实现决定。</p>
     *
     * @return 当前保存的主机详情
     */
    List<Details> findAll();

    /**
     * 创建一台 SSH 主机的应用命令。
     *
     * @param displayName                用户可识别的主机名称
     * @param hostname                   主机名、IPv4 地址或 IPv6 地址
     * @param port                       SSH 服务端口
     * @param username                   SSH 登录用户名
     * @param credentialReference        受控凭据存储中的凭据引用
     * @param expectedHostKeyFingerprint 连接时必须匹配的主机公钥指纹
     */
    record CreateCommand(
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
    }

    /**
     * 修改一台已有 SSH 主机配置的应用命令。
     *
     * @param hostId                     需要修改的主机标识
     * @param displayName                新的主机显示名称
     * @param hostname                   新的主机名、IPv4 地址或 IPv6 地址
     * @param port                       新的 SSH 服务端口
     * @param username                   新的 SSH 登录用户名
     * @param credentialReference        新的凭据引用
     * @param expectedHostKeyFingerprint 新的预期主机公钥指纹
     */
    record UpdateCommand(
        HostId hostId,
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
    }

    /**
     * 供入站适配器和其他模块读取的不可变主机详情。
     *
     * @param hostId                     主机的稳定标识
     * @param displayName                用户可识别的主机名称
     * @param hostname                   主机名、IPv4 地址或 IPv6 地址
     * @param port                       SSH 服务端口
     * @param username                   SSH 登录用户名
     * @param credentialReference        受控凭据存储中的凭据引用
     * @param expectedHostKeyFingerprint 连接时必须匹配的主机公钥指纹
     */
    record Details(
        HostId hostId,
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
    }
}
```

## 2. 主机持久化端口

文件：`linkssh-host/src/main/java/com/lavyoung/ai/linkssh/host/internal/application/port/outbound/HostRepository.java`

新增 deleteById(HostId) 定义持久化删除语义。端口继续只依赖 Host 类型和标识，不暴露 JDBC 或 SQLite 类型。

```java
package com.lavyoung.ai.linkssh.host.internal.application.port.outbound;

import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;

import java.util.List;
import java.util.Optional;

/**
 * 定义 Host 上下文持久化主机聚合的出站端口。
 *
 * <p>应用层通过该端口保存和查询主机聚合，基础设施适配器负责把聚合映射到
 * SQLite 或其他持久化技术。该端口不得暴露 JDBC、Spring Data 或数据库记录类型。</p>
 *
 * <p>密码、私钥和其他凭据正文不属于 {@link Host} 聚合，也不得通过该端口
 * 持久化。Repository 只能保存聚合中的 {@code CredentialReference}。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface HostRepository {

    /**
     * 保存主机聚合的当前状态。
     *
     * <p>主机标识不存在时创建持久化记录；已经存在时以相同标识原子更新。
     * 实现不得只写入部分字段，也不得改变聚合的主机标识。</p>
     *
     * @param host 需要保存的主机聚合
     * @throws NullPointerException 当主机聚合为 {@code null} 时抛出
     */
    void save(Host host);

    /**
     * 按主机标识幂等删除持久化配置。
     *
     * <p>实现应直接执行删除并依据受影响记录数返回结果，
     * 不通过先查询再删除判断存在性。</p>
     *
     * @param hostId 需要删除的主机标识
     * @return 实际删除记录时返回 {@code true}；记录不存在时返回 {@code false}
     * @throws NullPointerException 当主机标识为 {@code null} 时抛出
     */
    boolean deleteById(HostId hostId);

    /**
     * 根据主机标识查询主机聚合。
     *
     * @param hostId 需要查询的主机标识
     * @return 对应的主机聚合；不存在时返回空结果
     * @throws NullPointerException 当主机标识为 {@code null} 时抛出
     */
    Optional<Host> findById(HostId hostId);

    /**
     * 查询当前保存的全部主机。
     *
     * <p>没有保存任何主机时返回空集合，不返回 {@code null}。该方法不承诺结果
     * 顺序，排序属于应用查询用例的职责。</p>
     *
     * @return 当前保存的主机聚合，只读结果集合
     */
    List<Host> findAll();

}
```

## 3. 主机应用服务

文件：`linkssh-host/src/main/java/com/lavyoung/ai/linkssh/host/internal/application/HostApplicationService.java`

delete 只负责参数检查、写事务和调用端口，不把数据库操作搬进领域对象。创建、更新与查询保持现有行为。

```java
package com.lavyoung.ai.linkssh.host.internal.application;

import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.internal.application.port.outbound.HostRepository;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 编排主机配置创建、修改、删除和查询的应用服务。
 *
 * <p>这些操作围绕同一 Host 聚合和 Repository 边界，因此由一个内聚应用服务
 * 统一实现。主机配置的业务规则由 {@link Host} 聚合负责，持久化技术由
 * {@link HostRepository} 的基础设施适配器负责。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Service
@Transactional(readOnly = true)
public class HostApplicationService implements HostManagement {

    private final HostRepository hostRepository;

    /**
     * 创建主机管理应用服务。
     *
     * @param hostRepository 主机聚合持久化端口
     * @throws NullPointerException 当持久化端口为 {@code null} 时抛出
     */
    public HostApplicationService(HostRepository hostRepository) {
        this.hostRepository = Objects.requireNonNull(
            hostRepository,
            "Host repository must not be null"
        );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public HostId create(CreateCommand command) {
        Objects.requireNonNull(command, "Create host command must not be null");

        Host host = Host.create(
            command.displayName(),
            command.hostname(),
            command.port(),
            command.username(),
            command.credentialReference(),
            command.expectedHostKeyFingerprint()
        );

        hostRepository.save(host);
        return host.id();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public boolean update(UpdateCommand command) {
        Objects.requireNonNull(command, "Update host command must not be null");
        Objects.requireNonNull(command.hostId(), "Host id must not be null");

        Optional<Host> existingHost = hostRepository.findById(command.hostId());
        if (existingHost.isEmpty()) {
            return false;
        }

        Host host = existingHost.orElseThrow();
        host.updateConfiguration(
            command.displayName(),
            command.hostname(),
            command.port(),
            command.username(),
            command.credentialReference(),
            command.expectedHostKeyFingerprint()
        );

        hostRepository.save(host);
        return true;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public boolean delete(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");
        return hostRepository.deleteById(hostId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<Details> findById(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");

        return hostRepository.findById(hostId)
            .map(this::toDetails);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Details> findAll() {
        return hostRepository.findAll().stream()
            .map(this::toDetails)
            .toList();
    }

    private Details toDetails(Host host) {
        SshConnectionTarget target = host.connectionTarget();

        return new Details(
            host.id(),
            host.displayName().value(),
            target.hostname(),
            target.port(),
            target.username(),
            target.credentialReference(),
            target.expectedHostKeyFingerprint()
        );
    }
}
```

## 4. SQLite 适配器

文件：`linkssh-host/src/main/java/com/lavyoung/ai/linkssh/host/internal/infrastructure/persistence/sqlite/SQLiteHostRepository.java`

新增 DELETE_BY_ID_SQL 和 deleteById 实现。hosts.id 已是主键，所以影响行数只能是 0 或 1，使用 update() > 0 转为业务结果。所有行映射继续使用已有 HostRow，不引入新映射类型。

```java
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
 * 或运行中的 SSH Session。查询数据时通过 {@link Host#reconstitute} 重新执行
 * 领域校验，避免损坏的数据库记录绕过领域不变量。</p>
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
            host_key_fingerprint
        ) VALUES (
            :id,
            :displayName,
            :hostname,
            :port,
            :username,
            :credentialReference,
            :hostKeyFingerprint
        )
        ON CONFLICT (id) DO UPDATE SET
            display_name = excluded.display_name,
            hostname = excluded.hostname,
            port = excluded.port,
            username = excluded.username,
            credential_reference = excluded.credential_reference,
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
            host_key_fingerprint
        FROM hosts
        """;

    private static final RowMapper<HostRow> HOST_ROW_MAPPER = DataClassRowMapper.newInstance(HostRow.class);

    private final JdbcClient jdbcClient;

    /**
     * 创建 SQLite 主机仓储。
     *
     * @param dataSource SQLite 数据源
     * @throws NullPointerException 当数据源为 {@code null} 时抛出
     */
    public SQLiteHostRepository(DataSource dataSource) {
        this.jdbcClient = JdbcClient.create(Objects.requireNonNull(dataSource, "Data source must not be null"));
    }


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
        return this.jdbcClient.sql(DELETE_BY_ID_SQL)
            .param("id", hostId.value().toString())
            .update() > 0;
    }

    @Override
    public Optional<Host> findById(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");
        return this.jdbcClient.sql(FIND_BY_ID_SQL)
            .param("id", hostId.value().toString())
            .query(HOST_ROW_MAPPER)
            .optional()
            .map(HostRow::toDomain);
    }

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
```

## 验证与下一步

助手已适配两个测试替身并新增九个删除相关测试，Host 模块 90 个测试通过。
覆盖真实 SQLite 删除、重复删除、未知主机、null 参数、另一台主机不受影响，
应用写事务与失败触发回滚、真实数据库删除失败后的保留及恢复。

四个文件写完后，在仓库根目录执行：

```powershell
mvn -pl linkssh-host -am test
```

删除小步已验收，随后回到第 1-5 节的连接、断开和状态查询应用用例。
第 1-5 节整体仍未完成。

