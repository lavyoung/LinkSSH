# LinkSSH Interfaces

`linkssh-interfaces` 负责入站协议适配：校验请求格式，将传输 DTO 转换为公开应用命令，将结果转换为 HTTP 响应。REST 已实现。
首版终端继续采用 HTTP 生命周期与 WebSocket 数据传输；按
[ADR-0018](../docs/adr/0018-websocket-terminal-simplification.md) 收拢运行与清理职责。
终端 HTTP 生命周期与 WebSocket 数据路由共用同一流服务，真实 SSH 通道通过 Execution 公开用例操作。

## 公开边界与目录

根包 `com.lavyoung.ai.linkssh.interfaces` 公开 `HttpProblemDefinition`、`HttpProblems`、`LocalApiHttpProblems`，供 MVC 和
Bootstrap 前置过滤器共用。入站适配代码位于模块内部。

```text
internal/
├── rest/
│   ├── host/      # 主机 Controller 与 request/response DTO
│   ├── ssh/       # 凭据、主机信任、会话、终端 Controller 及 DTO
│   └── support/   # 问题响应、I18n、身份解析与协议异常映射
├── protocol/     # REST 与 WebSocket 共用的规范 UUID 文本解析
└── websocket/ssh/ # 终端流生命周期、二进制消息及客户端 JSON 控制消息
```

根包还公开 `CallerSessionValidity`，供长连接按可信会话标识重复检查有效性，
由认证装配方提供实现。它不接收令牌、不执行首次认证或主机授权；本地实现复用
Bootstrap 的现有会话对象；绑定、消息与读写循环复核有效性，失效时关闭流。

依赖 Host、Execution、Governance、Agent、Audit 的公开 API。Controller 不访问 Repository、数据库、SSH Client 或模型
SDK，不承载风险规则。协议及框架类型不进入业务模块，领域实体不直接作为传输 DTO。

## HTTP 入口

| 方法与路径                                     | 行为                                        |
|------------------------------------------------|---------------------------------------------|
| `GET /api/hosts`                               | 列出保存的主机配置                          |
| `POST /api/hosts`                              | 新建离线配置，成功返回 201 与 Location      |
| `GET /api/hosts/{hostId}`                      | 查询详情                                    |
| `PUT /api/hosts/{hostId}`                      | 完整更新配置，成功返回 204                  |
| `DELETE /api/hosts/{hostId}`                   | 删除配置，成功返回 204                      |
| `POST /api/hosts/{hostId}/credential/password` | 保存并关联首次密码凭据，成功返回 204        |
| `POST /api/hosts/{hostId}/host-key/probe`      | 观察公钥并返回限时确认信息，不建立信任      |
| `POST /api/hosts/{hostId}/host-key/confirm`    | 消费 confirmationId，核对快照后保存信任     |
| `POST /api/ssh-sessions`                       | 按 hostId 建立 SSH 会话，成功返回 201       |
| `GET /api/ssh-sessions/{sessionId}`            | 查询可信调用者所属会话                      |
| `DELETE /api/ssh-sessions/{sessionId}`         | 幂等断开会话，成功返回 204                  |
| `POST /api/ssh-terminals`                      | 打开已有 SSH 会话的 Shell/PTY，成功返回 201 |
| `DELETE /api/ssh-terminals/{terminalId}`       | 幂等关闭终端，成功返回 204，不断开父连接    |

凭据、信任、SSH 会话和终端路由仅在 `desktop-local` 启用；普通主机 CRUD 路由不使用该 Profile。此启用范围不等同于已实现远程认证与服务端凭据装配。

主机创建/更新只接收 `displayName`、`hostname`、`port`、`username`。详情返回 `hostId` 和派生的 `credentialConfigured`、
`hostKeyTrusted`，不返回凭据 UUID 或正文。连接缺少条件返回 409、`EXECUTION.CONFIGURATION_REQUIRED`
及缺失条件，不发起网络认证。更新普通配置不能直接授予信任。

密码入口使用默认 Jackson 绑定；正文 Advice 负责 64 KiB 上限和受控数组清理，超限返回 413、`REQUEST.BODY_TOO_LARGE`
。可信身份与路径先于正文解析。保存不覆盖已有凭据，不隐式授予信任或连接；临时数组在请求结束与 finally 中清理，技术异常保留
cause。确认请求仅携带 `confirmationId`，不接收任意可信指纹或调用者身份。

## 统一响应与身份

遵守 [ADR-0011](../docs/adr/0011-rest-component-reuse-and-maintainability.md)
和 [ADR-0012](../docs/adr/0012-localized-http-problem-facade.md)：

- `DefaultHttpProblems` 为统一实现，功能错误枚举维护稳定 code 和状态，文案由 `i18n/problems*.properties` 维护。每次创建独立
  ProblemDetail，不共享可变响应。
- 支持 `zh-CN`、`en-US`，默认中文；响应使用 `application/problem+json`、`Content-Language` 和 `Vary: Accept-Language`。未知
  code 由客户端统一兜底，客户端不能根据 message 判断业务行为。
- `CallerSession` 和 MVC 参数解析器复用已认证 Principal，业务正文不决定身份。Bootstrap 过滤器负责来源、CORS、认证和
  `no-store`；Controller 不复制这些规则。
- `CallerSession.fromLocalPrincipal` 统一适配本地 UUID Principal，缺失或格式非法时返回空，
  MVC 参数解析器转换为现有认证拒绝。读取 Principal 的技术故障保留原始异常传播。
  此适配不执行认证或有效性检查，也不假定远程认证使用相同 Principal 格式。
- 请求 Advice 只处理绑定、校验等协议错误，不捕获全部 RuntimeException 伪装为 400，不回显 rejectedValue、密码、原始请求或底层异常。
- 探测异常及终端入口已知 I/O 技术故障在转换前由 `DiagnosticRecorder` 记录一次有界脱敏诊断，响应仅带安全文案、稳定
  code 和 errorId；这不代表全项目日志设计均已落地。
- `SshTerminalProblemAdvice` 只适用于终端 Controller，通过 `UncheckedIOException` 匹配已知故障，返回 HTTP 500 和
  `EXECUTION.TERMINAL_FAILED`。匹配 cause 时仍接收原始外层异常，保留外层 suppressed 的诊断信息；原始线程中断恢复标记并
  继续传播。失败响应不表示终端已释放，不据此自动重试，也不捕获全部运行时异常。

`internal.diagnostics.SanitizedTrace` 统一提供纯脱敏栈格式化，HTTP 记录器已复用。
每异常最多保留 20 帧，包含根异常的关系最多 3 层，每异常最多展开 2 条 suppressed，
单帧最多 512 字符，最终 UTF-8 文本不超过 8 KiB。它不读取异常消息，不修改原始异常链，
也不写日志或生成 errorId；各最终边界仍负责日志级别、关联和避免重复记录。

JSON 严格输入由 Bootstrap 配置：拒绝重复字段、未知字段、尾随 JSON、浮点转整数和标量宽松转换。Controller 保留各用例特有的结果映射，不建立通用
CRUD 基类。

## 超时与终端边界

`SshTimeoutProperties` 统一绑定 `linkssh.ssh.timeouts`，默认值仅在类型中定义：

| 属性             | 默认值 | 用途                                          |
|------------------|--------|-----------------------------------------------|
| `probe`          | `10s`  | 公钥探测，另受 Execution 的 30 秒安全上限约束 |
| `connect`        | `10s`  | SSH 连接                                      |
| `authentication` | `10s`  | SSH 认证                                      |
| `close`          | `5s`   | 显式会话关闭                                  |
| `terminal-open`  | `10s`  | 显式终端打开                                  |
| `terminal-close` | `5s`   | 显式终端关闭                                  |

部署可独立覆盖，启动时拒绝空值、非正值和溢出。API 等待预算与 Execution 的 `linkssh.ssh.terminal.timeouts.close` 后台清理预算分开维护。

终端拒绝包括父连接不可用 404（`EXECUTION.SESSION_NOT_AVAILABLE`）、重复打开 409（`EXECUTION.TERMINAL_ALREADY_OPEN`）、容量耗尽
503（`EXECUTION.TERMINAL_CAPACITY_EXCEEDED`）；不可用响应不泄漏其他调用者的资源。

## 交互终端 WebSocket

HTTP 打开和关闭共用 `SshTerminalStreamService`。在打开 Shell 前预留流位置，
成功交付后允许握手；超时、身份失效或停机后晚到的终端仅供补偿清理，不能绑定。
HTTP 响应丢失时，未绑定期限仍由后端回收。

数据路径为 `GET /api/ssh-terminals/{terminalId}/stream`，子协议固定
`linkssh.terminal.v1`。路由、Handler 和生命周期随 `desktop-local` 装配。
握手经过既有本地认证过滤器，Origin 复用明确白名单；身份来自可信 Principal，
查询串、矩阵参数和多余子协议均拒绝。远程认证仍需独立装配。

运行职责如下：

| 类型                          | 职责                                                 |
|-------------------------------|------------------------------------------------------|
| `SshTerminalStreamService`    | 固定注入依赖，编排打开、绑定、消息与关闭             |
| `SshTerminalStream`           | 独占原始 WS、两个任务、在途数据、ACK、心跳与关闭结果 |
| `SshTerminalStreamRegistry`   | 有界登记与查询，不复制流状态或清理任务               |
| `SshTerminalWebSocketHandler` | 转交协议消息及原始连接回调，不执行阻塞 SSH I/O       |
| `SshTerminalStreamLifecycle`  | 一个周期检查及有界停机，清理使用独立执行器           |

两个任务实际启动后发送 READY。输入保留原始字节，不追加换行或解释命令；
每条流最多一个在途输入块，整块 write 成功才发送 INPUT_WRITTEN，禁止自动重放。
待执行 resize 合并为最新尺寸，并与已接受输入保持顺序。

输出每次最多交付一个块。客户端消费后发送精确 OUTPUT_ACK，后端才推进
`read(offset)`；重复 ACK 不续期，越界 ACK、错误心跳 nonce、分片和协议非法消息
拒绝。输出副本在确认或关闭后清理，原始终端缓存仍归 Execution 管理。

二进制与 JSON Codec 复用现有实现及共用样本。JSON Codec 从应用 JsonMapper 派生
不可变 reader/writer，固定重复字段、尾随内容、字段集合与字节大小校验，不修改
共享 Mapper。协议配置独立于桌面 Profile；路由配置负责实际注册和容器消息上限。
详见[二进制协议](../docs/development/terminal-binary-protocol.md)与
[控制协议](../docs/development/terminal-control-protocol.md)。

## 关闭与任务资源

DELETE、断连、EOF、身份失效、超时与停机请求同一流的关闭过程。并发调用方等待
同一份结果；调用方超时或中断不取消后台清理。读取、写入与网络关闭均不占用注册表锁。

只有 Shell 关闭、原始 WS 关闭回调、输入/输出主体退出都确认后才归还流额度。
请求 Future 取消不能代替任务退出。一个步骤失败仍尝试其余资源；失败保留原始异常、
登记和额度，只在显式关闭或停机时受控重试，不在周期中无限重试。
执行器暂时拒绝提交时保留关闭请求，由后续检查重新提交。

清理故障在最终边界脱敏记录一次，HTTP 仅返回安全 errorId；等待超时和清理失败
均不返回 204。传输技术故障以安全 WS 关闭状态结束，不保证断连时仍能交付 ERROR 帧。
关闭 Shell 保留父 SSH 连接。

复用 Spring 有界虚拟线程执行器：读写最大线程数为终端容量的两倍，清理为终端
容量，两者无等待队列。流生命周期先停止接入、请求收尾，再销毁执行器。
Spring 发送装饰器使用超限终止策略；容器同步发送及网络关闭不能据配置推断为
硬截止时间，慢发送与桌面联合停止预算仍须实际验收。

## 流配置

配置前缀为 `linkssh.ssh.terminal.stream`，默认值由配置类型维护，部署可覆盖：

| 属性               | 默认值 | 用途                                 |
|--------------------|--------|--------------------------------------|
| `attach-timeout`   | 10s    | 成功打开后等待握手绑定的共享预算     |
| `check-interval`   | 1s     | 身份、绑定及确认期限检查周期         |
| `shutdown-timeout` | 5s     | 流收尾与生命周期整体等待预算         |
| `ack-timeout`      | 30s    | 单块输出等待客户端消费确认           |
| `write-timeout`    | 5s     | 输入及尺寸操作预算                   |
| `read-timeout`     | 1s     | 单次有限读取，兼顾心跳和 ACK 检查    |
| `ping-interval`    | 15s    | 服务端心跳间隔                       |
| `pong-timeout`     | 10s    | 当前心跳回应预算                     |
| `send-timeout`     | 5s     | 串行发送等待及 Spring 装饰器发送限制 |

装配时校验非空、正数、纳秒范围和时间关系。发送预算受容器 int 毫秒范围限制。
流容量复用 `linkssh.ssh.terminal.max-terminals`，HTTP 调用方等待预算继续来自
`SshTimeoutProperties`，业务模块不读取这些传输配置。

## 验证

在仓库根目录执行：

```powershell
mvn -pl linkssh-interfaces -am test
mvn -pl linkssh-bootstrap -am test
```

Interfaces 测试覆盖组件与 MVC 协议；Bootstrap 测试覆盖真实 Boot JSON、本地过滤器及 HTTP 装配。使用业务门面替身的协议测试不能替代真实
SSH、系统密钥链和页面验收。真实 WS/MINA 回环覆盖实际认证过滤器及合成回显，不执行 OS 命令。
进度与验收证据见[项目规划](../PROJECT_PLAN.md)
和 [SSH 连接验收](../docs/development/ssh-connection-acceptance.md)。
