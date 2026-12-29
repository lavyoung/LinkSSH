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

`SshTerminalStreamRegistry` 按 `operationId` 统计传输额度，按 `terminalId` 反查同一条流。
流归属检查只决定能否访问该流。真实终端的访问权限、父连接占位、通道清理和终端额度由
[Execution](../linkssh-execution/README.md) 管理。传输层仅通过 `SshTerminalManagement` 请求关闭终端。

流对象通过原始 `Attachment` 保存候选连接代次，注册表在同一把锁内完成绑定预留、
确认和失败撤销。未知、无权、已到期、已有候选、活动中或停止接入时拒绝新绑定；
握手失败仅允许原始对象在原期限内返回 `WAITING_ATTACH`，不重置期限。
等值复制品、旧操作及旧候选回调不能激活或撤销当前连接，活动连接不允许重新绑定。
握手中和活动中的流复用现有显式关闭与停机清理；绑定超时只适用于等待或握手阶段。
请求关闭不归还流额度，清理失败保留登记。该状态能力已被握手拦截组件调用，
实际网络路由、连接及传输任务仍未接入，不代表活动连接资源已经能被完整回收。

`SshTerminalStreamService` 协调流打开、发布、数据连接归属及显式关闭。包内打开入口复用
`OpenCommand` / `OpenResult`，服务端 `OpenPolicy` 提供会话有效性检查、绑定预算和独立补偿预算。
网络打开前预留流额度，收到 `Opened` 后复核身份与打开总预算，再进入 `WAITING_ATTACH`。
打开未交付时的候选资源由 Execution 回收；交付后无法发布时，通过原预留取得补偿执行权，
复用正常关闭流程。补偿失败保留终端引用、原始故障及流额度，隐藏终端仅允许内部停机流程重试。
身份检查、用例调用和结果等待均在注册表锁外执行。绑定与握手共享从发布开始的有限预算，
失败补偿可使用独立预算，整个操作的耗时包含必要补偿。

流服务的绑定入口与确认入口接收服务端提供的 `CallerSessionValidity`，在注册表锁外
复核原可信身份，再由注册表原子处理状态。打开和绑定共用同一处有效性规则，检查
故障保留原始异常传播；失败握手撤销不要求身份仍然有效。确认失败或抛出异常时，
握手调用方仍须关闭候选网络连接并完成所需流收尾，活动期间仍须重复检查身份。
组件装配及回调状态验证不能代替实际 WebSocket 的活动期间失效回收。

`SshTerminalHandshakeInterceptor` 在 `desktop-local` 下作为组件装配，使用过滤器
提供的可信 Principal，复用 `CallerSession`、流服务和 `HttpProblems`。
入口要求 GET、唯一 `linkssh.terminal.v1` 子协议及应用部署前缀内的终端路径，
拒绝查询串和矩阵参数；未知、无权及已占用统一返回 404、
`EXECUTION.TERMINAL_NOT_AVAILABLE`，文案随请求语言协商。
原始 `Attachment` 同时保存在请求属性和候选会话属性中；升级发生异常或状态不是
101 时撤销本次候选，终端及其流额度仍保留。成功交接后由 Handler 再次检查身份
并确认绑定；该 Handler 尚未实现。拦截组件沿用既有认证、Origin 与 `no-store`
过滤规则，不自行注册网络路由、不启用自动扫描。

显式关闭按调用者和终端校验归属，包内关闭按原始预留和服务端原因校验登记。
两种入口共用 `closeWithinBudget`，将登记查询耗时计入同一预算，只有取得执行权
的一方调用 Execution；其他调用方在锁外等待共享结果。等待超时不取消实际清理，
自动超时请求不重试 `CLEANUP_FAILED`，清理失败仍保留登记和额度。

确认绑定时流接管原始 `WebSocketSession`，本轮关闭执行权保留同一连接引用。
连接关闭事实由 `connectionClosed` 核验原始绑定和原始连接后，在注册表锁外通知；
回调早于激活时撤销候选，停止接入后仍接收已有连接的关闭事实。
统一关闭使用共享剩余预算尝试 Shell 与数据连接，一方失败仍尝试另一方，保留
原始异常、suppressed、中断及严重错误。关闭请求返回或 `isOpen=false` 不证明回调
已到，等待超时保留登记和额度；重试复用已确认的连接关闭事实。
底层 `WebSocketSession.close` 不承诺可中断或满足硬截止时间，实际工作主体未退出
时清理协调器仍保留任务位置。当前实现未包含传输任务、在途载荷或实际 Handler，
这些资源接入后仍须纳入相同收尾条件，不能据此宣称实时终端已经完成。

`SshTerminalStreamConfiguration` 在 `desktop-local` 下将注册表和流服务装配为共享 Bean，
流容量复用 `linkssh.ssh.terminal.max-terminals`，实际终端操作注入 Execution 的
`SshTerminalManagement`。配置装配本身不打开 SSH 连接，也不启动流检查或传输任务。

`SshTerminalTaskConfiguration` 在 `desktop-local` 下装配专用任务组件：
`sshTerminalTaskScheduler` 负责轻量周期检查，使用单个平台线程；
`sshTerminalCleanupExecutor` 使用虚拟工作线程，最大并发复用终端容量且无等待队列，
满额时明确拒绝，不在提交线程执行阻塞清理。两者均由 Spring 初始化和销毁。
取消 Future 不代表工作主体退出；配置只提供任务资源，周期登记与停机顺序由生命周期所有者管理。

按 [ADR-0017](../docs/adr/0017-cohesive-terminal-cleanup-and-lifecycle.md) 收拢清理与生命周期：

- `SshTerminalCleanupCoordinator` 独占一张有界任务表，完整私有 `FutureTask` 在提交前
  创建和登记，复用 Spring 专用执行器。重复或满额不提交，拒绝只撤销未开始的本次任务。
  工作主体实际退出后在锁外观察结果，失败脱敏诊断一次，观察完成才归还任务位置。
  Future 不向外暴露取消能力，清理失败仍由流注册表保留资源额度。
- `SshTerminalStreamLifecycle` 使用 `SmartLifecycle` 和固定延迟 `TaskScheduler`，
  统一结果收集、绑定超时、停机封闭及共享预算排空。停机早于清理执行器；每条流最多
  接收一次本轮停机尝试，已在运行的任务先观察。中断或超时保留登记并报告未完成。
- `SshTerminalCleanupDiagnostics` 复用共享脱敏栈，分别记录清理、提交和全局生命周期
  故障；不输出异常消息或终端正文。日志故障使用受控控制台兜底，不改变资源状态。

生命周期 `isAutoStartup()` 当前为 false：组件装配不启动检查，HTTP/WS 接线及
Java/原生联合停机预算验收后再启用自动启动。显式启动后的容器关闭会执行流停机，
运行资源仍由 Execution 独占。未发布的旧任务票据、结果位置和交接异常已移除。

`SshTerminalStreamConfiguration` 同时绑定 `SshTerminalStreamProperties`。部署前缀为
`linkssh.ssh.terminal.stream`，默认值由配置类型维护：

| 参数               | 默认值 | 职责                                             |
|--------------------|--------|--------------------------------------------------|
| `attach-timeout`   | `10s`  | 从发布 WAITING_ATTACH 起计算的绑定与握手共享预算 |
| `check-interval`   | `1s`   | 生命周期检查任务的间隔，不承诺精确回收时限       |
| `shutdown-timeout` | `5s`   | 所有流在停止阶段共用的等待预算，不按流逐个累计   |

Boot 启动时拒绝非正时长、无法表示为 long 纳秒的值及超过绑定预算的检查周期。
这些参数与 HTTP 打开/关闭预算、Execution 后台清理预算分开维护。
共享停机预算已由生命周期组件的显式停止流程消费；等待耗尽不能作为任务退出
或资源释放的证据，自动启动及 Java 与原生进程的联合停止预算仍按 ADR-0016 后续验收。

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
