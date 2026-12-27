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
└── websocket/ssh/ # 终端流预留、双索引和绑定期限判断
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

当前 HTTP 入口直接调用终端用例，尚未接入流登记、WebSocket 绑定和未绑定超时回收。
应显式关闭终端或由进程停止清理。流收尾条件见 [ADR-0016 第 3 节](../docs/adr/0016-terminal-stream-ownership-and-flow-control.md)。

## 验证

在仓库根目录执行：

```powershell
mvn -pl linkssh-interfaces -am test
mvn -pl linkssh-bootstrap -am test
```

Interfaces 测试覆盖组件与 MVC 协议；Bootstrap 测试覆盖真实 Boot JSON、本地过滤器及 HTTP 装配。使用业务门面替身的协议测试不能替代真实
SSH、系统密钥链和页面验收。进度与验收证据见[项目规划](../PROJECT_PLAN.md)
和 [SSH 连接验收](../docs/development/ssh-connection-acceptance.md)。
