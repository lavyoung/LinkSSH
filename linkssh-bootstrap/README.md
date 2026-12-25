# LinkSSH Bootstrap

> 本地桌面运行配置为 `desktop-local`，资源为 `application-desktop-local.yml`
> 和 `logback-desktop-local.xml`。旧 `local-windows` 名称不再作为启动入口。
> Bootstrap 继续提供受限凭据目录及生命周期；Execution 内部自行组合平台
> DEK Adapter 和通用文件存储，跨模块不引用内部类型，详见 ADR-0014。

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

本地父进程通信的协议常量统一在包私有 `session.LocalApiProtocol`，初始化读取、
会话校验、HTTP Bearer 解析、就绪发布和关闭读取复用它。启动、就绪、关闭版本
分别命名，授权头与帧长度由协议字段派生。与 Rust 共用的公开合成样本见
[协议契约](../docs/contracts/README.md)，样本只作为测试资源，不进入生产 JAR。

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

Bootstrap 按技术职责组织：`configuration` 放数据源和凭据配置，`directory` 放
凭据目录生命周期，`session` 放本地 API 会话及受控输入帧解析。它们属于组合根
技术目录，不是新业务上下文；会话类型保持包内可见，测试镜像对应包。

- 通用非敏感配置可以写入 `application.yml`
- 环境差异通过 Profile 或环境变量处理
- 密码、私钥、令牌和模型密钥不得提交到版本库
- 本地专用配置文件必须加入 `.gitignore`
- 默认配置应能在没有外部基础设施的情况下完成上下文启动
- 本地数据目录由 `linkssh.storage.directory` 配置，默认位于
  `${user.home}/.linkssh/data`
- 测试必须覆盖该配置，不得向用户实际数据目录写入测试数据库
- SQLite 外键校验、忙等待超时和 WAL 模式由组合根统一启用

接入凭据录入和主机信任 HTTP 前，先按 ADR-0005 在 `application-desktop-local.yml`
收紧 `server.address` 为 `127.0.0.1`，源配置、重新打包及实际环回监听已完成核验。
开发端口继续沿用通用配置的 `8081`，对应 Vite 的环回代理；随机端口发现和受控
IPC 随 Tauri 生命周期实施。认证与来源过滤器已实现，完整桌面入口仍需接入启动
端、就绪发现和前端认证；环回监听本身不能替代这些保护。

包内 `LinkSshLocalApiSession` 已由用户完成，只保留受控启动令牌的摘要，校验
有效期并在成功后返回后端生成的调用者会话 UUID。七个专项及 17 项架构检查通过；
不代表入口已受保护。它是 Bootstrap 技术对象，不进入业务模块或 shared-kernel。

包内 `session.LinkSshLocalApiSessionInput` 已实现固定 37 字节帧解析，六个专项
测试通过；包含会话、目录装配和架构的 33 项验证通过。解析不等待 EOF、不关闭
调用方输入流。`readWithin` 已实现，六个专项连同帧与会话共 19 项通过，验证
调用方超时、中断及未交付或迟到会话的关闭；不保证任意底层流立即响应中断。

用户已新增 `configuration.LinkSshLocalApiSessionConfiguration`，把受控 stdin 和
会话装配为 Spring 生命周期资源，desktop-local 初始化时最多等待十秒，失败
终止启动；先关闭会话，再关闭输入流。`readWithin` 可见性已修正，六个装配专项
测试通过，覆盖单例、非懒加载、失败和清理顺序，不读取真实 System.in。两个
session 技术类型与 readWithin 公开仅供 Bootstrap 装配，内部 read 和会话构造器
无需公开。下一教程块为 `session.LinkSshLocalApiFilter`，校验环回来源、精确
Origin 白名单及 Bearer 令牌，把认证成功的会话身份包装为标准 Principal。
过滤器与 HTTP 注册已由用户实现，按来源→Spring CORS→令牌认证处理，通过单个
FilterRegistrationBean 注册，desktop-local.yml 显式配置开发 Origin。过滤器
十六项及 HTTP 装配五项通过，覆盖合法预检、普通 OPTIONS 认证、实际 401 的
跨域响应和 Servlet 注册；受影响 Reactor 回归通过，Bootstrap 142 项零失败，
包含十七项架构检查。原生启动令牌与进程对象已实现，两套十三项专项通过，仍未
接入 Tauri run、端口发现或前端认证，不发布凭据入口。当前不得把手动 java -jar
当作已经完成受控 stdin 初始化的启动方式。

当前教程块为 session.LinkSshLocalApiReadySignal，仅在 desktop-local 的所属
上下文收到 ApplicationReadyEvent 后，将实际端口发布为 LSRD/version/port 七字节
二进制帧。配套关闭 Banner，以 logback-desktop-local.xml 将普通日志输出到
stderr，stdout 保留给机器协议。组件和资源已完成，通知十项及资源两项专项通过，
受影响 Reactor 回归通过，Bootstrap 154 项零失败，包含十七项架构检查。原生端
尚未读取此帧，下一块实现受截止时间约束的读取器；就绪通知不代替后续 HTTP
认证验证、退出监测和真实管道联调。

使用可执行 JAR 启动时，修改源码配置不会更新正在运行的制品。需先在原终端停止
旧服务，执行 `mvn -pl linkssh-bootstrap -am package`，再以 `desktop-local` Profile
启动新 JAR，并检查实际监听地址。仅重启旧 JAR 仍会读取其原有打包配置。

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

`desktop-local` Profile 下，`LinkSshCredentialConfiguration` 根据配置创建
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

HTTP 问题响应按 ADR-0012 由 Interfaces 公开 HttpProblems 门面统一实现。
本地过滤器通过构造器注入该门面，拒绝响应与 MVC 共用枚举、MessageSource、语言
协商及 ProblemDetail JSON 转换器；Bootstrap 不访问 interfaces.internal。
过滤器仍负责认证、来源、CORS 和 no-store。Accept-Language 允许跨域发送，
Content-Language 可由客户端读取，原有身份绑定及 Bearer 挑战保持不变。

SSH 等待策略可在部署配置覆盖 linkssh.ssh.timeouts 的 probe、connect、
authentication、close（例如 probe: 15s）；定义与校验在 Interfaces，
默认值只维护一份，不能通过配置突破 Execution 的探测安全上限。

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
