# LinkSSH Interfaces

终端 HTTP 入口等待预算复用 `SshTimeoutProperties`：
`linkssh.ssh.timeouts.terminal-open` 默认 10s，
`linkssh.ssh.timeouts.terminal-close` 默认 5s，均支持独立部署覆盖并在启动时校验。
它们用于显式 API 调用，不替代 `linkssh.ssh.terminal.timeouts.close` 的后台资源
清理预算。

`SshTerminalController` 在 `desktop-local` 下提供以下生命周期入口：

- `POST /api/ssh-terminals`：从可信 CallerSession 和已校验的父连接/字符尺寸创建
  OpenCommand，调用公开终端用例；成功返回 201、终端响应及当前部署地址的 Location。
- `DELETE /api/ssh-terminals/{terminalId}`：按可信身份调用公开关闭用例，完成或
  幂等无操作返回 204；仅关闭终端，不断开父 SSH 连接。

错误定义复用 SshHttpProblems，文案来自中英文资源；缓存与认证仍由既有过滤器
统一保护。当前新增错误码如下（引入版本 0.1.0，尚无废弃版本）：

| 错误码                               | HTTP | 稳定语义                                           |
|--------------------------------------|------|----------------------------------------------------|
| EXECUTION.SESSION_NOT_AVAILABLE      | 404  | 父连接不存在、未认证或不属于当前调用者，统一不可用 |
| EXECUTION.TERMINAL_ALREADY_OPEN      | 409  | 同一父连接已有终端或正在打开，不自动替换           |
| EXECUTION.TERMINAL_CAPACITY_EXCEEDED | 503  | 终端容量已满，本次未创建终端                       |

旧客户端收到未知错误码使用既有统一兜底；不依赖 message 判断，不自动重放打开请求。
技术故障不转换为普通业务拒绝，保留 cause/suppressed；中断恢复标记后传播。
当前只接入生命周期，WS/原生桥接、绑定超时及页面数据传输尚未实现，不能据此
宣称终端已可交互。未绑定终端的回收须随数据连接所有权一并完成，当前开发阶段
应显式关闭或由进程停止清理，不将此入口作为完整终端上线验收。

## 模块职责

`linkssh-interfaces` 是系统的入站适配器模块，负责：

- 接收 REST 请求
- 提供 SSE 流式响应
- 提供 WebSocket 双向通信
- 校验请求的基本格式
- 将传输对象转换为应用用例输入
- 将应用结果转换为对外响应

## 模块边界

本模块只负责协议适配，不承载领域规则。

本模块：

- 不直接访问 Repository
- 不直接操作数据库
- 不直接创建 SSH Client
- 不直接调用具体 AI 模型客户端
- 不自行判断命令风险
- 不访问其他模块的 `internal` 包
- 不把 HTTP、SSE 或 WebSocket 类型传入领域层

Controller 只能调用业务模块公开的应用 API。

## 当前配置契约

ADR-0009 适配后 POST/PUT 主机请求仅含 displayName、hostname、port、username，
普通编辑不关联凭据或设置指纹。GET 响应包含这四项、hostId 以及派生布尔状态
credentialConfigured、hostKeyTrusted，不返回凭据 UUID 或正文。创建 201，更新
204，查询缺失 404 的协议不变。真实 HTTP 测试已同步新契约。

连接准备缺少条件时，POST /api/ssh-sessions 返回 HTTP 409 ProblemDetail：
code=EXECUTION.CONFIGURATION_REQUIRED，包含 credentialRequired 和
hostKeyTrustRequired。它是待用户操作状态，不是底层连接失败，不返回已注册
会话或可信指纹。该码随本次未发布基线引入，旧客户端对未知码使用统一兜底；
语义不复用为认证失败，后续全局错误码治理按 ADR-0007 独立推进。

## 包结构

当前进入教程第 1-6 节，已实现主机列表与详情的 REST 查询适配器，路径为
GET /api/hosts 与 GET /api/hosts/{hostId}。Controller 仅调用 HostManagement，
并转换为本协议独立 HostResponse。Bootstrap 的六个真实 HTTP 集成用例已验证
路由、JSON 字段、中文、空列表、404、非法 UUID 及 SQLite 装配。

已实现 POST /api/hosts、独立创建 Request/Response 及 Bean Validation，返回 201、
主机 ID 和 Location。27 个创建用例与六个查询用例通过，验证创建后查询、规范化、
字段遗漏与非法输入的 400，以及非法请求不改变已有数据。

已实现 PUT/DELETE /api/hosts/{hostId}；HostConfigurationRequest 与创建和完整更新
共用字段约束，成功 204，不存在 404。新增 13 个用例，主机 CRUD 合计 46 个 HTTP
测试通过，覆盖更新规范化、身份保留、非法请求保留原值和删除隔离。

已实现 GET/DELETE /api/ssh-sessions/{sessionId}，仅调用 Execution 公开门面。
GET 返回状态或 404，DELETE 幂等返回 204；与当前会话装配使用相同 desktop-local
Profile。采用公开门面替身验证协议，不连接平台密钥链或真实 SSH。

用户采用 request/response 分包：主机 DTO 位于 rest.host.request/response。
会话文件目录已对齐：Controller 位于 rest.ssh，响应位于 rest.ssh.response。
28 个会话协议与模块边界检查通过。

已实现 POST /api/ssh-sessions，ConnectSessionRequest 仅包含 hostId，
由后端生成会话 ID。成功返回 201、状态响应和 Location，未知主机返回 404；
既有失败分类通过安全 ProblemDetail 映射为 409/422/504/502/503/500，携带
failure 与 sessionId，不暴露底层异常。网络和认证预算由 SshTimeoutProperties 管理，默认各十秒；Controller 继续保持
desktop-local Profile。会话 MVC 测试已扩展至 29 个，全部通过，包括连接到查询、
断开的协议链路、全部失败映射和无 Profile 时禁用。密码正文 HTTP 入口现已接入，前端对接尚未
完成，不提前创建 SSE 或 WebSocket，也不提前实现远程模式装配。

适配器实现按实际需要放置在：

```text
com.lavyoung.ai.linkssh.interfaces.internal
├── rest
├── sse
└── websocket
```

对外请求和响应对象应放置在对应协议适配器包中，不复用领域实体作为网络传输对象。

## 依赖关系

```text
linkssh-interfaces
├── linkssh-host
├── linkssh-governance
├── linkssh-execution
├── linkssh-agent
└── linkssh-audit
```

本模块只允许调用上述模块的公开 API。

业务模块禁止反向依赖 `linkssh-interfaces`。

## API 设计约束

按 [ADR-0011](../docs/adr/0011-rest-component-reuse-and-maintainability.md) 和
[ADR-0012](../docs/adr/0012-localized-http-problem-facade.md) 执行。公共 HTTP
技术职责统一，通过组合与构造器注入复用，不建立通用 BaseController。

- 根包公开 HttpProblemDefinition、HttpProblems 和 LocalApiHttpProblems，供
  Controller、Advice 与 Bootstrap 前置过滤器共用；业务模块不依赖这些 HTTP 类型。
- internal.rest.support 的 DefaultHttpProblems 是唯一实现；I18n 基于 MessageSource，
  HttpProblemSpec 作为解析后的不可变快照校验状态、code 和文案。每次生成独立正文。
- HostHttpProblems、SshHttpProblems、RequestHttpProblems 按功能维护枚举，只有
  显式 code 和状态，资源键由 code 派生；HOST.NOT_FOUND 归 Host 枚举且只定义一次。
- response (definition) 返回完整响应；create (definition) 允许添加安全扩展字段，
  随后在同一请求上下文调用 responseBuilder (body)；write 用于 MVC 前的过滤器。
  旧静态工厂、Controller 的重复失败包装和过滤器手拼 JSON 已删除。
- 支持 zh-CN/en-US，默认中文；语言族及权重由共享 LocaleResolver 处理，禁用系统
  Locale 回退。UTF-8 资源在 i18n/problems*.properties；缺键使用安全通用文案。
  输出 application/problem+json、Content-Language，并合并 Vary: Accept-Language。
- CallerSession 和本地专用 MVC 参数解析器复用已认证身份；desktop-local 配置
  不假定远程主体也是 UUID。LocalApiAuthenticationAdvice 只映射专用认证拒绝；
  RequestProblemAdvice 只映射请求绑定与校验错误，不回显 rejectedValue。
- 缺失主机及会话的 404 现在返回带稳定 code 的问题正文；成功响应保持原有契约。
  不捕获全部 IllegalArgumentException、NPE 或 RuntimeException 转为客户端错误。

首次确认现有路由为 POST /api/hosts/{hostId}/host-key/confirm，仅 desktop-local
启用，请求只有 confirmationId；成功 204，主机不存在 404，失效确认、目标变化
或公钥冲突 409。由认证 Principal 绑定会话，不接受客户端身份或任意可信指纹。
HTTP 回归使用真实本地认证过滤器和公开应用门面替身，不连接 SSH 或数据库。
已新增 POST /api/hosts/{hostId}/host-key/probe，只取保存的主机目标，无请求体，
成功返回八字段待确认信息；不存在 404，目标变化或已有信任 409，资源繁忙 503。
当前入口及确认 HTTP 共 33 项，业务门面仍为替身。
探测技术失败通过 SshHostKeyProblemAdvice 映射为 504/502/500；转换前由
DiagnosticRecorder 记录一次有界脱敏诊断，响应只含稳定 code、文案和 errorId。
原始异常 message 不进入诊断，异常关系/栈/字符均有上限，中断恢复标记后传播。
这只覆盖探测边界，不代表完成全项目日志体系。密码 HTTP 入口见下文，前端真实登录链路尚未完成。

SshTimeoutProperties 在本模块绑定 linkssh.ssh.timeouts，probe/connect/authentication/
close 默认 10s/10s/10s/5s，可由部署配置覆盖，启动时拒绝空值、非正值和溢出。
probe 还受 Execution 公开的 30s 上限限制。默认值只在该记录声明，Controller 不再
维护预算常量，不把进程生命周期等不同职责并入同一个全局常量类。

组件、真实 MVC/过滤器及架构专项共 141 项通过，覆盖两种语言、资源完整性、
并发隔离、安全兜底、配置绑定与非法配置。MVC 使用业务门面替身，不连接真实 SSH。
最终全量构建与教程进度以 PROJECT_PLAN.md 为准。

密码请求当前复用默认 Jackson 属性绑定；ConfigurePasswordRequestBodyAdvice 只负责
64 KiB 正文上限、自有缓冲区及已交付请求的结束清理。超限返回统一 HTTP 413 和
REQUEST.BODY_TOO_LARGE，两种语言资源已配齐。该组件 13 项实际回归通过，包含
无长度头、伪造长度、边界大小、秘密不回显及 I/O 原因保留；密码路由协议验收见下文。
框架 JSON 严格输入规则在 Bootstrap 配置，实施与验证进度见 PROJECT_PLAN.md。

已实现 POST /api/hosts/{hostId}/credential/password，仅 desktop-local 启用。
CallerSession 与路径参数先于正文解析，复用 SshCredentialManagement.configurePassword
保存及关联凭据；成功 204，无主机 404，目标变化或已有凭据 409。响应不含密码或
凭据引用，当前操作不覆盖已有凭据、不授予信任或建立 SSH 会话。临时密码副本由
Controller finally 清零，请求对象提前关闭并保留统一请求结束兜底。JSON null
交由 Spring 必填正文检查返回 400，读取/存储/关联技术异常保留原原因传播。
实际密码 HTTP 24 项验证通过，覆盖 Boot JSON 配置、本地认证过滤器、双语拒绝、
正文限制、数组清理及异常传播；应用门面使用替身，真实服务器与 UI 联合验收仍待后续。

Controller 保留用例特有的结果到 HTTP 状态映射及 DTO 转换。身份解析不能替代
认证和主机授权；过滤器拒绝不经过 MVC Advice，不能遗漏其契约测试。bootstrap
中的过滤器不得依赖本模块 internal。本地 no-store 由现有过滤器管理，不被各
Controller 的 no-cache 覆盖。公共组件每次创建响应，不共享可变 ProblemDetail，
不接受原始异常、请求体或秘密作为响应内容。

纯函数可用职责明确的工具类，有依赖的职责用组合组件；多个实现共享稳定流程时
可用抽象父类。不得把允许继承误解为必须新增 BaseController，也不因减少重复
而隐藏不同接口的权限、事务和生命周期边界。组件与所有本轮调用点一起验证。

后续实现接口时遵循：

- 请求 DTO 与领域对象分离
- Controller 不包含业务决策
- 输入校验分为格式校验和领域规则校验
- 错误响应采用统一结构
- SSE 和 WebSocket 明确定义断线与取消语义
- 敏感数据不得出现在响应、异常或日志中
- API 版本策略在实际出现兼容需求时再引入

## 框架隔离

Spring MVC、WebFlux、SSE 和 WebSocket 都属于接口适配技术。

这些框架类型只能存在于本模块的适配器实现中，不得泄漏到业务模块的公开 API、应用层或领域层。
