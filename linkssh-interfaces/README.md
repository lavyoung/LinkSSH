# LinkSSH Interfaces

`linkssh-interfaces` 负责入站协议适配：校验请求格式，将传输 DTO 转换为公开应用命令，将结果转换为 HTTP 响应。REST 已实现；终端
WebSocket、SSE 尚未实现。实时终端实施约束见 [ADR-0016](../docs/adr/0016-terminal-stream-ownership-and-flow-control.md)。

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
Bootstrap 的现有会话对象，长连接调用与失效回收尚未接入。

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
- 请求 Advice 只处理绑定、校验等协议错误，不捕获全部 RuntimeException 伪装为 400，不回显 rejectedValue、密码、原始请求或底层异常。
- 探测异常在丢弃 cause 的协议边界由 `DiagnosticRecorder` 记录一次有界脱敏诊断，响应仅带安全文案、稳定 code 和
  errorId；这不代表全项目日志设计均已落地。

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

`SshTerminalStreamRegistry` 按 `operationId` 统计传输额度，按 `terminalId` 反查同一条流。
流归属检查只决定能否访问该流。真实终端的访问权限、父连接占位、通道清理和终端额度由
[Execution](../linkssh-execution/README.md) 管理。传输层仅通过 `SshTerminalManagement` 请求关闭终端。

`SshTerminalStreamService` 协调流打开、发布和待绑定终端的关闭。包内打开入口复用
`OpenCommand` / `OpenResult`，服务端 `OpenPolicy` 提供会话有效性检查、绑定预算和独立补偿预算。
网络打开前预留流额度，收到 `Opened` 后复核身份与打开总预算，再进入 `WAITING_ATTACH`。
打开未交付时的候选资源由 Execution 回收；交付后无法发布时，通过原预留取得补偿执行权，
复用正常关闭流程。补偿失败保留终端引用、原始故障及流额度，隐藏终端仅允许内部停机流程重试。
身份检查、用例调用和结果等待均在注册表锁外执行。绑定与握手共享从发布开始的有限预算，
失败补偿可使用独立预算，整个操作的耗时包含必要补偿。

显式关闭按调用者和终端校验归属，包内关闭按原始预留和服务端原因校验登记。
两种入口共用 `closeWithinBudget`，将登记查询耗时计入同一预算，只有取得执行权
的一方调用 Execution；其他调用方在锁外等待共享结果。等待超时不取消实际清理，
自动超时请求不重试 `CLEANUP_FAILED`，清理失败仍保留登记和额度。

`SshTerminalStreamConfiguration` 在 `desktop-local` 下将注册表和流服务装配为共享 Bean，
流容量复用 `linkssh.ssh.terminal.max-terminals`，实际终端操作注入 Execution 的
`SshTerminalManagement`。配置装配本身不打开 SSH 连接，也不启动流检查或传输任务。

`SshTerminalTaskConfiguration` 在 `desktop-local` 下装配专用任务组件：
`sshTerminalTaskScheduler` 负责轻量周期检查，使用单个平台线程；
`sshTerminalCleanupExecutor` 使用虚拟工作线程，最大并发复用终端容量且无等待队列，
满额时明确拒绝，不在提交线程执行阻塞清理。两者均由 Spring 初始化和销毁。
取消 Future 不代表工作主体退出；本配置尚未登记周期任务，也未接入流生命周期停机。

`SshTerminalCleanupTasks` 按 `operationId` 对待提交及运行中的清理任务去重并限制数量。
原始 Ticket 区分提交前登记和主体开始：提交明确被拒绝时只能撤销未开始任务，运行中
任务由工作线程在主体及必要异常处理结束后释放。迟到或其他组件的票据不能操作当前
登记。任务登记独立于流登记，任务结束不表示 SSH 资源已释放，也不释放清理失败流的额度。

`SshTerminalCleanupDispatcher` 组合任务登记与注入的 `AsyncTaskExecutor`：登记后提交，
提交故障撤销未开始的票据，工作主体通过 finally 释放任务登记。重复或容量不足返回
已有拒绝原因，执行器提交异常继续传播，清理异常及 suppressed 由内部 Future 保留。
成功提交返回只读 Completion，不暴露取消能力；调用方必须保留句柄并观察结果，
等待超时或中断不取消实际清理。该组件与任务登记由 `SshTerminalTaskConfiguration`
装配为共享 Bean，通过 Qualifier 明确选择专用清理执行器；该装配不自动启动周期扫描或观察任务结果。

`SshTerminalCleanupDiagnostics` 是清理失败的最终诊断组件，复用共享脱敏栈并返回诊断 UUID。
日志携带固定操作名、operationId 和服务端关闭原因，不携带调用者身份或终端正文；
清理本身超时/中断使用 WARN，其他技术故障使用 ERROR。结果所有者负责单次记录，
正常关闭、普通取消事实和尚未取得的任务结果不调用此入口。

`SshTerminalCleanupObservation` 保存单次 Accepted 的观察状态，每份结果必须由唯一
观察对象持有。未就绪时返回空，成功结果或已诊断失败结果可重复读取；并发观察由一个
处理者发布结果，其他观察者复用结果。观察超时或中断不取消任务，意外 Future 取消继续
传播且不被缓存为清理完成。该组件不释放流额度。

`SshTerminalCleanupResults` 在任务提交前预留有界结果位置，接收后绑定唯一观察对象，
结果消费前持续计额。snapshot 返回不可变位置快照，collect 在锁外观察与诊断，
再在锁内取得单次消费权；仅返回安全结果，不携带 Future 或原始异常。观察异常保留
位置，明确未接收任务才允许撤销未绑定位置。结果位置释放不代表流资源已回收。
该结果组件由 `SshTerminalTaskConfiguration` 在 `desktop-local` 下装配为共享 Bean，
容量复用 `linkssh.ssh.terminal.max-terminals`，注入共享诊断组件；结果位置与任务登记
独立计额。结果收集的生命周期所有者和周期检查链路仍待接入。

`SshTerminalCleanupSubmission` 统一结果预留、任务提交和句柄绑定。重复或满额不提交
新任务，明确未接收才撤销本次结果位置；普通提交异常保留原始原因及撤销故障。
接收后的交接故障通过内部 HandoffFailure 保留原始位置和只读句柄，不撤销位置、
取消任务或自动重试；严重故障不按普通提交拒绝处理。该入口由
`SshTerminalTaskConfiguration` 在 `desktop-local` 下装配为共享 Bean，复用已有结果登记
及专用清理调度组件。创建 Bean 不触发清理，也不负责释放流或 SSH 资源额度。

`SshTerminalStreamConfiguration` 同时绑定 `SshTerminalStreamProperties`。部署前缀为
`linkssh.ssh.terminal.stream`，默认值由配置类型维护：

| 参数             | 默认值 | 职责                                             |
|------------------|--------|--------------------------------------------------|
| `attach-timeout` | `10s`  | 从发布 WAITING_ATTACH 起计算的绑定与握手共享预算 |
| `check-interval` | `1s`   | 生命周期检查任务的间隔，不承诺精确回收时限       |

Boot 启动时拒绝非正时长、无法表示为 long 纳秒的值及超过绑定预算的检查周期。
这些参数与 HTTP 打开/关闭预算、Execution 后台清理预算分开维护。

注册表通过 `findAttachTimeoutCandidates()` 查询到期的原始预留，返回不可变快照。
查询不改变状态或释放额度，停止后返回空列表；后续清理仍须通过 `beginClose` 复核
原始登记和关闭条件。关闭中与清理失败的流不会被周期扫描重复选入。

当前 HTTP 入口直接调用终端用例，尚未接入流登记、WebSocket 绑定和未绑定超时回收。
流服务打开入口暂时保持包级可见，需在生命周期检查和错误映射就绪后与关闭入口一起接线。
使用当前 HTTP 入口时应显式关闭终端或由进程停止清理。
流收尾条件见 [ADR-0016 第 3 节](../docs/adr/0016-terminal-stream-ownership-and-flow-control.md)。

二进制 Codec 校验完整消息的版本、方向、位置和长度，正文复用可关闭的
`SshTerminalData`。客户端控制 Codec 从注入的 `JsonMapper` 派生不可变
`ObjectReader`，固定重复字段及尾随 JSON 拒绝，校验 UTF-8 字节上限、字段集合与数值格式。
两类 Codec 均不执行 SSH 操作，也不替代流服务的连接归属、输入顺序、输出 ACK 或心跳匹配校验。
服务端控制消息使用独立的 SshTerminalServerControl 表达，包含 Ready、
InputWritten、Resized、Ping、End 和 Failure。类型构造不改变流状态，也不执行网络发送。
SshTerminalServerControlCodec 从共享 Mapper 派生不可变 ObjectWriter，
按固定字段输出紧凑 JSON，序号及位置使用十进制字符串，尺寸使用 JSON 整数。
收发两端通过 SshTerminalControlProtocol 共用控制消息字节上限与 UTF-8 校验。
`SshTerminalProtocolConfiguration` 将两个 JSON Codec 注册为单例 Bean，
共用 Spring Boot 提供或部署方明确替换的 `JsonMapper`。协议配置不依赖本地桌面
Profile，不创建 SSH 连接、流任务或 WebSocket 路由。
Failure 仅编码受控 FailureCode 和可选 errorId，技术故障必须携带诊断关联标识。
字段非空检查不证明诊断已记录，消息构造和编码也不承担原始异常记录及实际连接关闭。
规范 UUID 解析统一通过 `internal.protocol.UuidText`，认证入口保留大小写兼容，
心跳入口额外要求小写文本。协议样本见[二进制消息](../docs/development/terminal-binary-protocol.md)
与[控制消息](../docs/development/terminal-control-protocol.md)。

## 验证

在仓库根目录执行：

```powershell
mvn -pl linkssh-interfaces -am test
mvn -pl linkssh-bootstrap -am test
```

Interfaces 测试覆盖组件与 MVC 协议；Bootstrap 测试覆盖真实 Boot JSON、本地过滤器及 HTTP 装配。使用业务门面替身的协议测试不能替代真实
SSH、系统密钥链和页面验收。进度与验收证据见[项目规划](../PROJECT_PLAN.md)
和 [SSH 连接验收](../docs/development/ssh-connection-acceptance.md)。
