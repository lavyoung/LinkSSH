# LinkSSH Host

`linkssh-host` 是主机管理限界上下文，负责保存主机身份、SSH 连接配置、凭据引用
和已经确认的主机公钥指纹。它不建立或持有 SSH 会话，也不保存密码、私钥正文和
瞬时连接状态。

## 公开 API

模块根包 `com.lavyoung.ai.linkssh.host` 是 Spring Modulith 的公开 API 面：

- 身份和值类型：`HostId`、`CredentialReference`、`SshHostKeyFingerprint`
- 跨上下文连接契约：`SshConnectionTarget`
- 主机管理门面：`HostManagement`
  - `HostManagement.CreateCommand`
  - `HostManagement.UpdateCommand`
  - `HostManagement.Details`
  - 创建、修改、单查和列表操作

其他模块和入站适配器只能依赖这些公开类型，不得访问 `internal`。

## 目录结构

```text
com.lavyoung.ai.linkssh.host
├─ HostManagement
├─ HostId、CredentialReference
├─ SshHostKeyFingerprint、SshConnectionTarget
└─ internal
   ├─ domain
   │  ├─ Host
   │  └─ HostDisplayName
   ├─ application
   │  ├─ HostApplicationService
   │  └─ port
   │     └─ outbound
   │        └─ HostRepository
   └─ infrastructure
      └─ persistence
         └─ sqlite
```

`internal.infrastructure.persistence.sqlite` 是后续 SQLite Repository Adapter 的
固定位置；该目录在实现适配器前不提前创建空包。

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
- 创建、修改、单查和列表围绕同一 Host 聚合与 Repository 边界，由一个内聚的
  `HostApplicationService` 实现；出现独立事务、数据源或安全策略后再拆分。
- Domain 不依赖 Spring、SQLite、JDBC、SSH SDK 或 HTTP 类型。
- Infrastructure 负责数据库映射，不向内层泄漏数据库记录或驱动异常。
- Repository 只保存 `CredentialReference`，不保存凭据正文。

## 模块依赖

`linkssh-host` 的生产代码只依赖：

- `linkssh-shared-kernel`
- Spring Modulith API（仅用于声明模块边界）

迁移集成测试额外使用 Flyway 和 SQLite JDBC。它们当前为测试作用域；正式运行时
依赖和数据源由 `linkssh-bootstrap` 在实现 SQLite Adapter 后统一装配。

Execution 上下文可以通过公开的 `SshConnectionTarget` 使用主机连接契约，但不得
访问 Host 聚合、Repository 或 SQLite Adapter。

## SQLite 迁移

首版主机表由 `src/main/resources/db/migration/V1__create_hosts.sql` 创建，只保存
Host 聚合的非敏感持久化状态。表中保存 `CredentialReference`，不保存密码、私钥
或其他凭据正文，也不保存运行中的 SSH Session 状态。

- Flyway 迁移使用默认的 `db/migration` 路径。
- 所有模块共享同一个 Schema History，版本号必须在整个应用中唯一并单调递增。
- 不使用 `IF NOT EXISTS` 掩盖迁移历史错误。
- 已经发布或在持久数据库执行过的迁移不得原地修改，后续结构变化必须新增迁移。
- SQLite 迁移脚本内不手写事务边界，事务生命周期交由 Flyway 管理。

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
