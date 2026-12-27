# LinkSSH Bootstrap

`linkssh-bootstrap` 是后端组合根，提供 `com.lavyoung.ai.linkssh.LinkSshApplication` 启动入口，装配业务模块、SQLite/Flyway、本地凭据目录及桌面本地
API 生命周期，生成可执行 Spring Boot JAR。它不定义领域规则或实现业务用例，业务模块不得反向依赖它。

## 目录与依赖

```text
com.lavyoung.ai.linkssh
├── LinkSshApplication
├── configuration/     # 数据源、凭据目录及本地 API 配置
├── directory/         # 凭据目录生命周期
└── session/           # 本地认证、受控输入、就绪与关闭协议
```

组合根依赖 Host、Execution、Governance、Agent、Audit、Interfaces 和 Local Storage 的公开边界，不访问它们的 `internal`
。扫描基础包根目录以发现模块配置；实际能力仍受 Profile 和具体 Adapter 的可用性约束。

## 配置与数据

通用配置位于 `src/main/resources/application.yml`。本地桌面统一启用 `desktop-local`，对应 `application-desktop-local.yml`
和 `logback-desktop-local.xml`，平台 DEK Adapter 由 Execution
内部集中选择，见 [ADR-0014](../docs/adr/0014-desktop-local-and-platform-assembly.md)。

| 配置                                | 默认值                              | 职责                                                     |
|-------------------------------------|-------------------------------------|----------------------------------------------------------|
| `server.port`                       | `8081`                              | 普通后端开发端口；一体桌面由启动参数选择随机端口         |
| `linkssh.storage.directory`         | `${user.home}/.linkssh/data`        | SQLite 数据目录，可通过 `LINKSSH_DATA_DIRECTORY` 覆盖    |
| `linkssh.credentials.directory`     | `${user.home}/.linkssh/credentials` | 本地凭据目录，可通过 `LINKSSH_CREDENTIAL_DIRECTORY` 覆盖 |
| `linkssh.credentials.namespace`     | `com.lavyoung.ai.linkssh`           | 本地系统密钥链命名空间                                   |
| `linkssh.local-api.allowed-origins` | 本地桌面配置中显式列出              | 浏览器开发来源和打包页面来源白名单                       |

一体桌面运行时由 Tauri 显式传入应用数据根目录下的 `data`、`credentials` 子目录，不会因使用上述默认值而隐式迁移开发数据。秘密不得放入配置、命令行或环境变量。

`LinkSshDatabaseConfiguration` 创建同一个 `DataSource`，启用 SQLite WAL、外键校验和 5 秒忙等待；Flyway 执行全局唯一版本的迁移，Host
Repository 使用该数据源。测试必须使用临时目录，不访问个人数据库。

`LinkSshCredentialDirectory` 委托 Local Storage 创建受限目录并持有独占锁，通过 `linkSshCredentialDirectory` Path Bean 供
Execution 使用。关闭容器释放锁，保留目录和固定锁文件。该锁只保护凭据目录，不代表整个 SQLite 数据目录具有同一约束。

SSH 等待预算由 Interfaces 的 `SshTimeoutProperties` 绑定；会话容量、后台关闭预算及终端缓冲由 Execution 配置校验，含义见各模块
README。组合根不重复实现规则。

## 桌面本地 API 生命周期

Tauri 启动 Java 子进程后，通过 stdin 发送固定初始化帧；后端最多等待 10 秒，失败则终止启动。会话仅保留令牌摘要，固定有效期为
30 分钟，不自动续期。本地过滤器校验环回来源、Host、精确 Origin、CORS 和 Bearer，将可信身份包装为 Principal，并统一设置
`no-store`。环回监听本身不能替代认证。

`LinkSshLocalApiSession` 同时实现公开的 `CallerSessionValidity`，现有 Bean 可按
该接口注入。认证与有效性检查共用时钟、固定到期时间及同步关闭状态，过期清除
摘要且不因时钟回退恢复；检查不续期、不替代主机授权。终端流尚未调用此能力。

应用就绪后，stdout 发布实际端口的二进制帧，普通日志写入 stderr。关闭时读取受控关闭帧；父进程退出导致输入结束时也触发资源回收。Java/Rust
协议及合成样本见[协议契约](../docs/contracts/README.md)，不得在 stdout 混入普通业务日志。

过滤器通过 Interfaces 公开的 `HttpProblems` 门面输出安全双语 ProblemDetail，不依赖 Interfaces 内部实现。凭据正文与令牌不得进入日志或问题响应。

## 构建与启动

在仓库根目录执行：

```powershell
mvn -pl linkssh-bootstrap -am clean verify
java -jar .\linkssh-bootstrap\target\linkssh-bootstrap-0.1.0-SNAPSHOT.jar
```

普通启动可用于主机配置与上下文调试；本地凭据、信任和 SSH 入口需要 `desktop-local` 及完整受控启动协议。它不是已经完成认证装配的远程
SSH Server。桌面开发与发布按[桌面说明](../linkssh-desktop/README.md)和[打包说明](../linkssh-desktop/packaging/README.md)
执行。源码更新后须重建 JAR，已有运行进程或 ZIP 不会自动获得新配置。

## 验证与限制

测试覆盖配置绑定、临时 SQLite、凭据目录锁、输入协议、本地认证过滤器、真实 HTTP 装配及 Spring 生命周期。Spring Modulith
校验模块公开边界，ArchUnit 校验分层和禁止依赖。完整架构验证执行根目录 `mvn clean verify`。

跨平台 DEK、远程认证、活动终端停机及崩溃恢复按[项目规划](../PROJECT_PLAN.md)和对应 ADR 验收；普通启动成功不能替代这些验证。
