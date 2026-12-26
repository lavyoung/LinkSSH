# LinkSSH Host

`linkssh-host` 是主机管理限界上下文，负责保存主机身份、SSH 连接配置、凭据引用
和已经确认的主机公钥指纹。它不建立或持有 SSH 会话，也不保存密码、私钥正文和
瞬时连接状态。

## 公开 API

模块根包 `com.lavyoung.ai.linkssh.host` 是 Spring Modulith 的公开 API 面：

- 身份和值类型：`HostId`、`CredentialReference`、`SshHostKeyFingerprint`、`SshEndpoint`
- 跨上下文连接契约：`SshConnectionTarget`
- 主机管理门面：`HostManagement`
  - `HostManagement.CreateCommand`
  - `HostManagement.UpdateCommand`
  - `HostManagement.Details`
  - `HostManagement.ConnectionPreparation`、`Ready`、`Pending`
  - 创建、修改、删除、单查、列表和连接准备查询

普通创建与更新只接收名称和 `SshEndpoint`，不关联凭据或直接授予服务器信任。
凭据关联通过 `associateCredential` 独立写用例，核对录入时的目标快照，同引用
重复关联幂等，其他已有引用不被覆盖；不接收密码正文，也不自动授予主机信任。
`confirmHostKey` 核对探测时的配置快照，首次保存信任、相同信任幂等并拒绝覆盖
不同信任。Execution 先验证并消费短期确认记录，再调用该门面；HTTP 不直接提交
可信指纹。事务测试中的替身仅验证事务声明与回滚请求，不代替数据库行为验证。
详情只包含配置和派生准备状态；连接用例通过 `prepareConnection` 查询同一配置
快照的完整目标或缺少条件，主机不存在返回空结果。准备齐备不等于服务器可达、
凭据存储可用或认证成功。`HostKeyTrust` 保持在 Host 内部领域边界。

其他模块和入站适配器只能依赖这些公开类型，不得访问 `internal`。

## 目录结构

```text
com.lavyoung.ai.linkssh.host
├─ HostManagement
├─ HostId、CredentialReference
├─ SshEndpoint、SshHostKeyFingerprint、SshConnectionTarget
└─ internal
   ├─ domain
   │  ├─ Host
   │  ├─ HostDisplayName
   │  └─ HostKeyTrust
   ├─ application
   │  ├─ HostApplicationService
   │  └─ port
   │     └─ outbound
   │        └─ HostRepository
   └─ infrastructure
      └─ persistence
         └─ sqlite
            ├─ HostRow
            └─ SQLiteHostRepository
```

`internal.infrastructure.persistence.sqlite` 保存 SQLite Repository Adapter 及其
私有行映射类型。`HostRow` 只描述数据库记录，并通过领域工厂还原 `Host`，不得
作为公开 API 或领域对象使用。

## 调用方向

```text
入站适配器
    → 模块根包公开 UseCase
    → internal.application
    → internal.domain
    → internal.application.port.outbound
    ← internal.infrastructure 实现端口
```

- Application 只编排用例，不承载主机名称、端口或身份等核心规则。
- 创建、修改、删除、单查、列表及连接准备围绕同一 Host 聚合与 Repository 边界，由一个内聚的
  `HostApplicationService` 实现；出现独立事务、数据源或安全策略后再拆分。
- Domain 不依赖 Spring、SQLite、JDBC、SSH SDK 或 HTTP 类型。
- Infrastructure 负责数据库映射，不向内层泄漏数据库记录或驱动异常。
- Repository 只保存 `CredentialReference`，不保存凭据正文。

主机配置删除经 HostManagement.delete → HostApplicationService 的写事务 →
HostRepository.deleteById → SQLite 的参数化 DELETE 执行。实际删除返回 true，
不存在或重复删除返回 false；数据库失败继续传播，不转换为 false。删除不隐式删除
可能共享的凭据，也不隐式关闭 SSH 会话。测试验证幂等、参数、隔离、事务及失败恢复。

## 模块依赖

`linkssh-host` 的生产代码依赖：

- `linkssh-shared-kernel`
- Spring Modulith API（仅用于声明模块边界）
- Spring JDBC（仅用于 SQLite 基础设施适配器）
- Spring Context（仅用于应用服务和适配器装配）
- Spring Transaction（仅用于声明应用用例的事务边界）

迁移及 Repository 集成测试额外使用 Flyway 和 SQLite JDBC。正式运行时的
`DataSource`、Flyway 和 SQLite 驱动由 `linkssh-bootstrap` 统一装配；Host 的
Domain 和 Application 不读取数据库路径，也不依赖 SQLite 驱动类型。

Execution 上下文可以通过公开的 `SshConnectionTarget` 使用主机连接契约，但不得
访问 Host 聚合、Repository 或 SQLite Adapter。

## SQLite 迁移

首版主机表由 `src/main/resources/db/migration/V1__create_hosts.sql` 创建，只保存
Host 聚合的非敏感持久化状态。表中保存 `CredentialReference`，不保存密码、私钥
或其他凭据正文，也不保存运行中的 SSH Session 状态。

未发布开发基线以当前 V1 为准，早期不同校验和的开发库需显式重建或切换全新
目录，不自动删除数据库或凭据。这一开发基线处置不作为后续修改已执行迁移的惯例。

- Flyway 迁移使用默认的 `db/migration` 路径。
- 所有模块共享同一个 Schema History，版本号必须在整个应用中唯一并单调递增。
- 不使用 `IF NOT EXISTS` 掩盖迁移历史错误。
- 已经发布或在持久数据库执行过的迁移不得原地修改，后续结构变化必须新增迁移。
- SQLite 迁移脚本内不手写事务边界，事务生命周期交由 Flyway 管理。

## 持久化链路

```text
HostManagement
    → HostApplicationService
    → HostRepository
    ← SQLiteHostRepository
    → JdbcClient
    → SQLite
```

- `SQLiteHostRepository` 使用参数化 SQL，创建和修改统一采用按 `HostId` 冲突更新。
- `HostRow` 集中承担数据库行与领域聚合之间的双向转换，避免每个 Repository
  方法重复映射，也不抽取跨上下文的通用 Mapper。
- `HostApplicationService` 在应用层定义事务边界：创建和修改使用写事务，查询
  使用只读事务；Repository 不自行决定一个完整业务用例的事务范围。
- 运行时通过 WAL 和忙等待超时协调并发写入。独立 Host 的并发保存及写锁释放后
  重试已经由真实文件数据库验证；相同 Host 的竞争修改当前仍是后写覆盖，不具备
  乐观锁语义。
- 数据库只保存 Host 的非敏感状态和 `CredentialReference`；凭据正文由 Execution
  的 Credential Store Adapter 管理，具体平台范围见该模块说明。

## 禁止事项

- 不创建 `common`、`utils`、`manager`、`entity`、`po` 或通用 `model` 目录。
- 不把数据库表结构直接当作领域聚合。
- 不在 Controller 中直接调用 Repository。
- 不在主机配置中保存 `ClientSession`、连接状态或启动命令。
- 不允许通过关闭主机密钥校验换取连接成功。
- 不在关系数据库中保存密码、私钥、Token 或其他凭据正文。

## 验证

```powershell
mvn -pl linkssh-host -am test
```

只验证迁移测试时使用：

```powershell
mvn -pl linkssh-host -am "-Dtest=HostMigrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

只验证 Repository Adapter 时使用：

```powershell
mvn -pl linkssh-host -am "-Dtest=SQLiteHostRepositoryTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

只验证应用事务边界时使用：

```powershell
mvn -pl linkssh-host -am "-Dtest=HostApplicationTransactionTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

只验证 SQLite 并发写入与失败恢复时使用：

```powershell
mvn -pl linkssh-host -am "-Dtest=SQLiteHostRepositoryConcurrencyTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

范围与进度统一见[项目规划](../PROJECT_PLAN.md)，离线配置与首次信任设计见
[ADR-0009](../docs/adr/0009-host-enrollment-and-first-use-trust.md)。
