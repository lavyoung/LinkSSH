# LinkSSH Interfaces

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
GET 返回状态或 404，DELETE 幂等返回 204；与当前会话装配使用相同 local-windows
Profile。采用公开门面替身验证协议，不连接平台密钥链或真实 SSH。

用户采用 request/response 分包：主机 DTO 位于 rest.host.request/response。
会话文件目录已对齐：Controller 位于 rest.ssh，响应位于 rest.ssh.response。
28 个会话协议与模块边界检查通过。

已实现 POST /api/ssh-sessions，ConnectSessionRequest 仅包含 hostId，
由后端生成会话 ID。成功返回 201、状态响应和 Location，未知主机返回 404；
既有失败分类通过安全 ProblemDetail 映射为 409/422/504/502/503/500，携带
failure 与 sessionId，不暴露底层异常。网络和认证各十秒，Controller 继续保持
local-windows Profile。会话 MVC 测试已扩展至 29 个，全部通过，包括连接到查询、
断开的协议链路、全部失败映射和无 Profile 时禁用。凭据正文入口与前端对接尚未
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

按 [ADR-0011](../docs/adr/0011-rest-component-reuse-and-maintainability.md) 执行：
公共 HTTP 技术职责必须统一，不在每个 Controller 复制问题响应、身份解析和
缓存/认证策略。规划组件位于 internal.rest.support；HttpProblems 统一问题响应
构造，CallerSession 与 MVC 参数解析器适配已认证身份，实际需要的异常处理器
负责协议异常映射。HttpProblems 已接入会话及主机信任 Controller，组件、会话、
确认 HTTP 与架构共 81 项验证通过；CallerSession、本地专用 MVC 参数解析器、
401 Advice 及 WebMvcConfigurer 注册已接通，Controller 已移除自身的 Principal
解析。配置仅在 local-windows 启用，不假定远程认证主体名称也是 UUID。
实际完成状态以 PROJECT_PLAN.md 第 11 节为准。

已新增不可变 HttpProblemSpec，在创建定义时集中验证状态、code 和受控文案；
HttpProblems.response(spec) 直接生成完整问题响应，create(spec) 供添加明确的
安全扩展字段。每次调用生成独立正文，定义可复用，不共享可变 ProblemDetail。
本轮组件及确认/会话/架构合计 88 项通过；按功能集中的错误目录、Controller
重复包装移除及 SSH 超时配置仍待后续步骤。

首次确认现有路由为 POST /api/hosts/{hostId}/host-key/confirm，仅 local-windows
启用，请求只有 confirmationId；成功 204，主机不存在 404，失效确认、目标变化
或公钥冲突 409。由认证 Principal 绑定会话，不接受客户端身份或任意可信指纹。
HTTP 回归使用真实本地认证过滤器和公开应用门面替身，不连接 SSH 或数据库。
探测路由、密码入口及真实登录流程尚未交付。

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
