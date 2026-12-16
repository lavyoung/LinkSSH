# LinkSSH Bootstrap

## 模块职责

`linkssh-bootstrap` 是 LinkSSH 后端应用的组合根，负责：

- 提供 Spring Boot 启动入口
- 装配各个业务模块
- 加载运行时配置
- 装配 SQLite 数据源并执行 Flyway 迁移
- 生成可执行应用程序 JAR
- 执行完整应用上下文测试

## 模块边界

本模块只负责应用装配，不承载业务逻辑。

本模块：

- 不定义领域实体
- 不实现应用用例
- 不直接访问 Repository
- 不实现 SSH、AI 或审计规则
- 不保存密码、私钥或模型密钥
- 不被业务模块反向依赖

## 启动入口

```text
com.lavyoung.ai.linkssh.LinkSshApplication
```

启动类位于基础包根目录，使 Spring 能够扫描：

```text
com.lavyoung.ai.linkssh.host
com.lavyoung.ai.linkssh.governance
com.lavyoung.ai.linkssh.execution
com.lavyoung.ai.linkssh.agent
com.lavyoung.ai.linkssh.audit
com.lavyoung.ai.linkssh.interfaces
```

## 依赖关系

```text
linkssh-bootstrap
├── linkssh-host
├── linkssh-governance
├── linkssh-execution
├── linkssh-agent
├── linkssh-audit
├── linkssh-interfaces
└── linkssh-local-storage
```

只有 `bootstrap` 可以承担最终应用装配职责。

业务模块不得依赖 `linkssh-bootstrap`。

## 配置原则

- 通用非敏感配置可以写入 `application.yml`
- 环境差异通过 Profile 或环境变量处理
- 密码、私钥、令牌和模型密钥不得提交到版本库
- 本地专用配置文件必须加入 `.gitignore`
- 默认配置应能在没有外部基础设施的情况下完成上下文启动
- 本地数据目录由 `linkssh.storage.directory` 配置，默认位于
  `${user.home}/.linkssh/data`
- 测试必须覆盖该配置，不得向用户实际数据目录写入测试数据库
- SQLite 外键校验、忙等待超时和 WAL 模式由组合根统一启用

## 本地持久化装配

`LinkSshDatabaseConfiguration` 只负责部署相关的数据源创建，不包含 Host 业务
规则。启动后 Flyway 使用同一个 `DataSource` 执行 `db/migration` 下的全局迁移，
Host 模块的 `SQLiteHostRepository` 再通过 Spring JDBC 访问该数据源。

```text
application.yml
    → LinkSshDatabaseConfiguration
    → DataSource
    → Flyway migration
    → SQLiteHostRepository
```

## 本地凭据目录生命周期

`local-windows` Profile 下，`LinkSshCredentialConfiguration` 根据配置创建
`LinkSshCredentialDirectory`。该生命周期对象委托 local-storage 创建受限目录并
取得独占锁，通过 `linkSshCredentialDirectory` Path Bean 向 Execution 提供目录。
Spring 容器关闭时调用 close 释放锁，目录及固定锁文件保留。

目录权限、所有权检查及文件锁实现集中在 local-storage。Bootstrap 不访问
Execution internal，也不在组合根重新实现文件权限规则。当前锁只保护配置的
凭据目录，不代表 SQLite 或其他数据目录已采用同一单进程约束。

目录配置测试验证 Profile 未启用时不创建资源、关闭容器释放锁、第二个容器
初始化失败且不会释放首个容器的锁。测试只使用临时目录，不访问系统密钥链。

## 构建

```powershell
mvn -pl linkssh-bootstrap -am clean verify
```

## 运行

完成构建后执行：

```powershell
java -jar linkssh-bootstrap\target\linkssh-bootstrap-0.1.0-SNAPSHOT.jar
```

看到 Spring Boot 启动完成日志后，说明后端骨架已经可以独立运行。

## 模块化验证

项目使用 Spring Modulith 验证应用模块边界。

每次执行：

```powershell
mvn clean verify
```

都会检查：

- 应用模块是否可以被识别
- 模块之间是否存在循环依赖
- 是否访问其他模块的内部包
- 是否出现未声明的跨模块依赖
- `shared` 是否被识别为共享模块

模块允许的依赖声明在各模块根包的 `package-info.java` 中。

## 代码级架构验证

项目使用 ArchUnit 补充验证以下约束：

- 限界上下文之间不存在循环依赖
- Domain 不依赖 Spring、数据库、SSH、AI SDK 或外层实现
- Application 不依赖 Infrastructure
- Controller 不直接访问 Repository
- Agent 不直接访问 Host 或 SSH Client
- 业务模块不反向依赖 Interfaces
- 其他模块不能访问某个模块的 `internal` 包

ArchUnit 与 Spring Modulith 分工如下：

- Spring Modulith 验证逻辑应用模块及其公开边界
- ArchUnit 验证代码分层、安全依赖和命名约束
