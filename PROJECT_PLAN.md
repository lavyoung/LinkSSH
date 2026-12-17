# LinkSSH 项目规划

> 本文件是 LinkSSH 项目范围、架构和迭代计划的唯一事实来源。
> 所有功能开发和架构调整必须符合本文件；发生方向变化时，应先修改规划或新增 ADR，再修改代码。

## 1. 文档状态

- 状态：Active
- 规划版本：1.35
- 最后更新：2026-12-17
- 当前阶段：暂停额外扩展，第 1-5 节核心用例验收完成，开始第 1-6 节 HTTP 接口对接
- 技术基线：Java 21、Maven 3.9+、Spring Boot 4.1.x
- Maven 坐标：`com.lavyoung.ai:linkssh`
- 基础包名：`com.lavyoung.ai.linkssh`
- 版本策略：`${revision}` + Flatten Maven Plugin

## 2. 项目愿景

LinkSSH 是一个面向开发者和运维人员的 AI SSH 智能终端。

项目通过 AI Agent、SSH、命令风险控制和执行审计，帮助用户完成服务器巡检、日志分析、故障诊断和受控命令执行。

LinkSSH 长期专注于服务器连接、远程执行、运维 Agent、风险治理和操作审计。
Workspace、代码理解、代码修改与 Coding Agent 不在本仓库演进，由未来独立的
LinkCode 仓库承载。

## 3. 当前范围

第一阶段包含：

- 主机与 SSH 连接配置
- 凭据引用与主机指纹
- SSH 终端和命令执行
- SFTP 基础能力
- Agent 对话与工具调用
- 命令风险分级
- 高风险操作人工审批
- 操作审计
- REST、SSE 和 WebSocket 接口
- Tauri 桌面客户端
- 自包含桌面部署与可选远程服务部署

## 4. 明确不在当前范围

以下能力不得在当前阶段提前建设：

- Workspace 领域
- LinkCode、Workspace 或代码智能体
- 多 Agent 协作
- RAG 知识库
- Kubernetes 运维
- 微服务拆分
- 消息队列
- 复杂工作流引擎
- 多租户商业化系统

其中 LinkCode、Workspace 和代码智能体属于独立产品边界，不得作为本仓库模块
加入。其他规划外能力如需引入，必须新增 ADR，说明业务需求、替代方案、依赖
影响和迁移成本。

LinkSSH 与未来 LinkCode 可以统一使用 `com.lavyoung.ai` Maven Group ID 和相同
工程规范，但必须使用各自的基础包、发布版本和仓库生命周期。当前不提前提取
跨仓库共享模块；形成稳定且真实的复用需求后，再通过独立 ADR 评估公共制品。

## 5. 架构原则

采用：

- 领域驱动设计
- 模块化单体
- 按限界上下文纵向划分模块
- 模块内部使用分层和六边形架构
- 端口与适配器隔离外部框架
- 领域事件解耦跨模块副作用
- 同一业务核心支持自包含桌面和远程服务两种装配拓扑

不采用全局巨型 `domain`、`application`、`infrastructure` 模块。

## 6. 规划模块

| 模块 | 职责 |
|---|---|
| `linkssh-shared-kernel` | 极少量稳定的共享领域类型 |
| `linkssh-local-storage` | 本地所有者专用文件权限、受限目录和独占目录锁技术支持 |
| `linkssh-host` | 主机、连接配置、凭据引用和主机指纹 |
| `linkssh-execution` | SSH 会话、命令执行和文件传输 |
| `linkssh-agent` | AgentRun、对话、工具调用和模型适配 |
| `linkssh-governance` | 风险策略、授权和人工审批 |
| `linkssh-audit` | 操作审计和执行追踪 |
| `linkssh-interfaces` | REST、SSE 和 WebSocket 入口 |
| `linkssh-bootstrap` | Spring Boot 启动及本地或远程运行模式装配 |
| `linkssh-desktop` | Tauri、React、TypeScript 客户端及本地后端生命周期管理 |

## 7. 模块依赖规则

允许的主要依赖方向：

```text
interfaces → 各业务模块公开 API
agent → execution、governance
execution → host、governance
execution.infrastructure → localstorage
bootstrap → localstorage
audit → 其他模块发布的事件契约
业务模块 → shared-kernel
bootstrap → 所有需要装配的模块
```

强制规则：

1. 模块之间只能访问公开 API。
2. 禁止访问其他模块的 `internal` 包。
3. 禁止循环依赖。
4. Domain 不依赖 Spring、数据库、SSH、AI SDK 或 Web 框架。
5. Application 负责用例编排，不承载核心业务规则。
6. Infrastructure 实现应用层或领域层定义的端口。
7. Controller 不直接访问 Repository。
8. Agent 不直接获得 SSH Client。
9. 模型生成的命令必须经过治理模块。
10. Audit 不参与主业务决策。
11. 业务模块不得感知桌面本地或远程服务部署模式。
12. 桌面端和 Tauri 不得绕过应用用例直接访问 SQLite 或凭据存储。

### 7.1 模块内部目录约定

`linkssh-local-storage` 是 ADR-0008 接受的技术支持模块，根包公开两个具体技术类，
模块内不建立领域与应用分层。它不依赖其他 LinkSSH 模块，仅供组合根和业务模块的
Infrastructure 使用，不向 shared-kernel 放置文件权限或锁工具。

业务模块使用模块根包作为 Spring Modulith 的公开 API 面，内部实现统一放入
`internal`，目录含义如下：

```text
com.lavyoung.ai.linkssh.<context>
├─ public commands, queries, results, use cases, value types and events
└─ internal
   ├─ domain
   ├─ application
   │  └─ port
   │     └─ outbound
   └─ infrastructure
      └─ <technology>
```

- 模块根包只放其他模块或入站适配器需要使用的稳定契约。优先使用围绕同一聚合
  的内聚应用门面收拢 Command、Result 和操作，禁止为每个 CRUD 方法机械创建
  独立公开接口；根包不放 Service 实现、Repository 实现、数据库记录或框架配置。
- `internal.domain` 只放聚合、实体、值对象和领域服务，不按数据库习惯创建
  `entity`、`po` 或 `model` 大杂烩。
- `internal.application` 放应用用例实现。同一聚合、同一事务与依赖边界下的相关
  操作优先由一个内聚应用服务实现；只有依赖、事务、安全策略或生命周期明显不同时
  才拆分。用例数量尚少时保持扁平，不提前创建 `command`、`query`、`service`
  多层目录。
- `internal.application.port.outbound` 只放数据库、凭据存储、网络客户端等真实
  外部边界的端口。
- `internal.infrastructure.<technology>` 放端口适配器及其私有数据库映射类型，
  例如 `internal.infrastructure.persistence.sqlite`。
- 测试包镜像生产代码的职责位置。每个进入功能开发的模块必须提供模块 README，
  说明职责、公开 API、内部目录、依赖方向和禁止事项。
- 当前不创建额外 `api` 子包。若公开契约显著增长，需要先评估 Spring Modulith
  Named Interface 和迁移成本，再通过规划或 ADR 调整，禁止各模块自行分裂结构。

## 8. 安全基线

必须满足：

- SSH 主机密钥校验
- 凭据不进入 Prompt
- 凭据不写入普通日志
- 命令风险分级
- 高风险操作人工确认
- 审批绑定主机、命令、参数、用户和有效期
- 命令超时、取消和输出限制
- 工具最小权限
- 完整操作审计
- 敏感字段脱敏
- 禁止模型绕过治理模块直接执行命令
- 本地后端只绑定环回地址，并使用随机端口和短生命周期会话认证
- SQLite 不保存凭据正文，凭据只通过可替换的受控存储按引用解析
- 桌面本地凭据采用“每凭据独立 32 字节 DEK + AES-256-GCM 凭据文件”；操作系统
  密钥链只保存 DEK，凭据正文、密文和密文路径均不进入 SQLite
- 操作系统密钥链或加密文件不可用时明确失败，不得降级到明文文件、环境变量、
  命令行参数、内存临时存储或数据库密文字段

## 9. 可读性规则

- 包名和类名使用统一业务语言。
- 避免 `common`、`manager`、`helper`、`utils` 大杂烩。
- 应用服务围绕聚合与一致事务边界组织相关用例，不按 CRUD 方法机械拆分类。
- 领域事件使用过去式命名。
- 端口只建立在真实外部边界上。
- 不为简单 CRUD 强行创建复杂聚合。
- 每个模块必须说明职责、公开 API 和依赖。
- 重要架构决策必须记录在 `docs/adr`。
- 新模块必须先更新本文件。

## 10. 迭代计划

### P0：项目骨架

状态：已完成

- [x] 建立 Maven 父工程
- [x] 配置 CI-Friendly Version 与 Flatten Maven Plugin
- [x] 创建后端业务模块
- [x] 创建 Spring Boot 启动模块
- [x] 接入 Spring Modulith
- [x] 建立 ArchUnit 架构测试
- [x] 建立 ADR 目录
- [x] 建立统一代码和构建规范
- [x] 完成空项目构建验证

验收命令：

```powershell
mvn clean verify
```

### P0.1：桌面端基础工程

状态：已完成

- [x] 确定前后端同仓库、独立构建
- [x] 初始化 Tauri 2 + React + TypeScript 工程
- [x] 安装前端依赖
- [x] 验证 Web 构建
- [x] 验证 Rust 工程
- [x] 验证 Tauri 桌面应用启动
- [x] 建立桌面端基础目录说明

本阶段只建立可运行的空骨架，不实现页面业务或前后端联调。

### P0.2：桌面端静态界面骨架

状态：已完成

- [x] 接入 Tailwind CSS 4
- [x] 接入 Zustand 状态管理
- [x] 按需建立前端目录
- [x] 实现 VS Code 风格三栏静态布局
- [x] 验证 Web 构建与 Tauri 桌面启动

本阶段只建立主机列表、终端区域和 AI 对话区域的静态界面骨架，不实现主机
CRUD、SSH 连接、终端运行时、Agent 调用或前后端联调。

界面以 shadcn/ui Dashboard 为视觉基线，采用低装饰、高信息密度、细边框、
小圆角和设计令牌驱动的明暗主题；结合桌面工具场景实现主机、终端与 AI 助手
三栏布局。当前只借鉴视觉语言并按需实现组件，不整套复制管理后台模板。

本地 Codex Proxy RS 界面作为辅助视觉参考，用于品牌标识、认证页、输入控件和
轻量技术背景等细节。主工作台的信息架构与组件风格仍以 shadcn/ui Dashboard
为准，避免混用两套视觉语言。

左侧主机栏参考其侧边栏密度：桌面宽度约 `252px`，导航行高约 `46px`，使用
`20px` 线性图标、`14px` 半粗文字、`12px` 图文间距和 `8px` 圆角；选中项采用
低对比底色和加粗文字，悬停状态保持克制。顶部放置 LinkSSH 品牌与连接概览，
中部展示主机分组和主机列表，底部放置连接状态、主题与设置入口；窄窗口使用
带遮罩的抽屉，不复制参考项目的管理菜单业务结构。

### P0.3：桌面端多面板界面与主题

状态：已完成

- [x] 建立浅色、深色、午夜和森林四套语义主题
- [x] 建立简体中文与英文国际化基础设施
- [x] 实现 Header 与 ActivityBar
- [x] 将主机、文件、SFTP 和设置入口拆分为左侧工作区
- [x] 实现左右面板的显示、隐藏与拖拽调整宽度
- [x] 建立设置弹窗并支持主题与终端外观配置
- [x] 完善 AI 助手静态会话结构
- [x] 让终端静态面板跟随应用主题
- [x] 验证 Web 构建与 Tauri 桌面交互

本阶段严格对应教程第 1-2 节，只实现界面结构、主题和本地交互。文件树、
SFTP、终端和 AI 对话仍使用静态演示数据，不接入真实后端能力。Markdown
消息不得通过自行拼接 HTML 的方式渲染；后续引入渲染器时必须保证内容净化。
用户可见文案必须通过国际化资源键管理，首期支持简体中文和英文；演示数据、
命令输出、协议字段和后端原始错误不得与界面文案混在同一翻译资源中。

### P0.4：双部署拓扑与自包含交付

状态：设计完成，实施未开始

- [x] 接受 ADR-0005，确定自包含桌面与远程服务双部署拓扑
- [ ] 建立统一 API Endpoint 与运行模式配置
- [ ] 由 Tauri 管理本地 Java 后端启动、健康检查和优雅关闭
- [ ] 使用精简 Java 21 Runtime 和后端制品生成自包含安装包
- [ ] 本地后端使用环回随机端口和短生命周期会话认证
- [ ] 收紧 Tauri CSP 和 Capability
- [ ] 验证无 JDK、无外部数据库和无 LinkSSH 服务环境下的桌面启动
- [ ] 验证远程模式不启动本地后端并复用相同 API 契约

两种模式共享同一业务模块，不维护两套领域实现。完整桌面安装包始终包含本地
运行能力；远程模式由用户显式选择，连接失败时不得静默切换或自动合并数据。

### P0.5：异常与日志体系设计及渐进迁移

状态：设计提案已形成，等待评审

- [x] 盘点现有凭据、SSH、Host 和 Bootstrap 的失败表达与日志
- [x] 提出 ADR-0007，定义上下文失败契约、日志责任及协议映射设计
- [x] 补充诊断记录契约、取消与中断、错误码兼容、脱敏预算、磁盘降级及重试关联设计
- [ ] 确认 ADR-0007 的异常归属、诊断边界和迁移顺序
- [ ] 统一凭据异常命名并拆出 Execution 内部脱敏诊断协作者
- [ ] 修正 SSH 凭据失败映射并建立故障关联 ID
- [ ] 建立 Bootstrap 日志输出、轮转和第三方日志级别配置
- [ ] 建立转换点登记、错误码清单及漏调/重复记录的负面 fixture
- [ ] 验证脱敏预算、故障限流、磁盘压力和审计准入/恢复边界
- [ ] 随真实 REST 入口实现 ProblemDetail、requestId/MDC 和错误映射
- [ ] 随流式及审计功能实现异步上下文、取消和审计边界验证

保留现有模块集合，详细设计与迁移验收见 ADR-0007。公开失败契约由各业务上下文
维护，协议与日志技术配置分别归属 Interfaces 和 Bootstrap。

### P1：主机管理

状态：进行中

- [ ] 创建主机
- [ ] 修改主机
- [ ] 主机分组和标签
- [ ] 凭据引用
- [ ] SSH 主机指纹
- [ ] 主机连接测试

### P1.1：SSH 安全连接基础

状态：已完成

- [x] 评估 SSH 客户端并接受 ADR-0003
- [x] 在 Host 上下文定义连接目标、凭据引用与主机指纹契约
- [x] 在 Execution 上下文定义 SSH 会话生命周期和出站端口
- [x] 接入 Apache MINA SSHD 2.20.x 基础设施适配器
- [x] 强制校验 known_hosts 或已固定的主机指纹
- [x] 实现连接、断开、重复连接和状态查询
- [x] 覆盖成功、认证失败、指纹不匹配、超时和资源释放测试
- [x] 使用本地可控 SSH Server 完成自动化集成验证
- [x] 提供不落盘凭据的可选真实服务器冒烟测试说明

本阶段对应教程第 1-3 节，只建立安全的 SSH Session 生命周期。不得暴露底层
`ClientSession`，不得将密码或私钥正文放入领域模型、公开 API、普通日志或测试
配置，不得通过关闭主机密钥校验换取连接成功。命令执行和 SFTP 仍由后续步骤
实现；任何命令执行必须先建立治理边界。

### P1.2：主机配置本地持久化

状态：第 1-4 节核心已完成，本地凭据安全扩展暂停

- [x] 梳理教程第 1-4 节并识别凭据、运行状态和主机信任边界
- [x] 确定桌面本地模式使用 SQLite 保存非敏感持久化数据
- [x] 确定关系库只保存 `CredentialReference`，不保存密码或私钥正文
- [x] 定义 Host 聚合、值对象和 Repository Port
- [x] 完成主机创建、查询、修改和列表应用用例及测试
- [x] 设计 SQLite 表结构和版本化迁移
- [x] 实现 SQLite Repository Adapter
- [x] 建立 Host 应用服务事务边界并验证提交、只读和回滚语义
- [x] 定义 Credential Store Port 并建立最小权限契约测试
- [x] 评估本地操作系统凭据存储并接受 ADR-0006
- [x] 实现版本化凭据文件格式与 AES-256-GCM Credential Store Adapter
- [x] 验证文件 Adapter 同引用并发串行化、更新失败保留旧数据及跨资源失败重试
- [x] 实现 Windows Credential Manager DEK Adapter
- [x] 验证真实 Windows DEK 读写、重复创建拒绝、幂等删除及新 JVM 读取
- [x] 在 Execution 内部定义 local-windows 凭据 Bean 装配
- [x] Bootstrap 提供受限凭据目录、非敏感命名空间和凭据目录单写入者生命周期
- [x] 按 ADR-0008 创建 local-storage 技术模块并迁移两个消费者的重复文件安全逻辑
- [x] 为现有 SSH 会话 Adapter 建立 Spring 启停装配并验证客户端与凭据解析器的关闭顺序
- [ ] 验证装配后的凭据保存、重启读取与 SSH 连接链路
- [ ] 在对应桌面交付阶段实现 macOS Keychain 与 Linux Secret Service Adapter
- [x] 覆盖 Repository 迁移、约束、并发和失败恢复集成测试

用户已明确暂停额外扩展，保留已完成实现和未提交改动。第 1-4 节核心完成不等于
第一章全部完成；当前按用户最新要求回到第 1-5 节，依次补齐 1-5、1-6、1-7。
公开 SSH 会话用例及原章节所需的最小连接链路属于第一章必需内容，按原文推进；
不借此恢复跨平台密钥链、整体日志迁移或其他非章节必需扩展。

SQLite 文件只允许 Java 后端访问，保存在操作系统应用数据目录。运行中的 SSH
Session 状态属于 Execution，不写入主机配置表；严格主机密钥校验不能设计为
可关闭选项；连接后自动执行命令不属于普通主机配置。

所有业务模块共享同一个 Flyway Schema History。放入 `db/migration` 的版本化
迁移必须使用全库唯一且单调递增的版本号，禁止每个模块分别从 `V1` 开始，也禁止
修改已经发布或在持久数据库执行过的迁移脚本；结构变化通过新增迁移表达。

当前已验证多个独立 Host 的并发写入和数据库写锁超时后的恢复。相同 Host 的竞争
更新尚未引入版本号，语义仍为后写覆盖；未来出现多窗口或多用户同时编辑需求时，
必须先设计乐观并发控制，不能把 SQLite 的写入串行化等同于无丢失更新。

### P2：远程执行

状态：进行中

- [x] SSH 会话生命周期
- [ ] 交互式终端
- [ ] 命令执行
- [ ] 命令取消和超时
- [ ] 输出流
- [ ] SFTP 基础能力

### P3：治理与审计

状态：未开始

- [ ] 风险分级
- [ ] 审批请求
- [ ] 审批有效期
- [ ] 命令参数绑定
- [ ] 审计事件
- [ ] 敏感信息脱敏

### P4：AI Agent

状态：未开始

- [ ] Spring AI 模型适配器
- [ ] AgentRun 生命周期
- [ ] 对话上下文
- [ ] Tool Calling
- [ ] SSH 工具适配
- [ ] Agent 执行过程流式输出
- [ ] Token、耗时和失败指标

### P5：桌面客户端

状态：未开始

- [ ] 桌面应用构建与发布
- [ ] React 页面结构
- [ ] 主机管理界面
- [ ] 终端界面
- [ ] Agent 对话界面
- [ ] 审批界面
- [ ] Tauri 最小权限配置

## 11. 当前迭代

### 当前学习主线：补齐原教程第一章

已读取本地第 1-5 节正文，并核对第 1-6、1-7 节的目标及流程。后续按下表推进，
每节均完成行为验证后才能标记完成，不以额外技术建设替代原章节验收。

| 节次 | 原章节目标 | 当前状态与缺口 |
|---|---|---|
| 1-1 至 1-3 | 工程、UI、SSH 基础连接 | 已完成既有验收 |
| 1-4 | 连接配置库表及持久化 | 核心已完成 |
| 1-5 | 连接配置 CRUD、连接/断开/状态查询用例及测试 | 核心用例已验收，沿用既有 Host/Execution 安全边界 |
| 1-6 | 后端连接管理 API 与前端交互对接 | 推进中；主机 CRUD 与会话协议已验收，真实主机列表和选择同步已接入，待表单及会话交互 |
| 1-7 | 终端打开、输入、输出、尺寸调整与断连处理 | 未完成；等待 1-6 验收 |

第 1-5 节继续沿用 Host 与 Execution 分工。主机删除是按 HostId 幂等删除配置，
由 HostManagement、HostApplicationService、HostRepository 和 SQLite Adapter
贯通；实际删除返回 true，不存在返回 false。删除不隐式清理可能共享的凭据，也
不对运行中的会话执行隐式操作。应用写用例负责事务，Adapter 使用单条参数化 DELETE，
不增加迁移脚本、软删除、回收站或新的服务接口。

主机删除已由用户完成四个生产文件，助手补充九个删除相关测试，Host 模块 90 个
测试通过，覆盖幂等、未知标识、null 拒绝、共享凭据引用的其他主机不受影响、写事务
提交与失败触发回滚，以及真实 SQLite 删除失败后的保留与恢复。
当前教程直接在对话中讲解并给出完整文件代码，文档仅作参考，不替代逐步教学。

已新增 SshSessionManagement 门面与 SshSessionApplicationService 实现，
按 HostId 调用 HostManagement 读取已保存的连接信息，再委托 SshSessionPort。
同一门面收拢连接、断开和状态查询，继续区分 HostId 与 SshSessionId。主机不存在
时 connect 返回 Optional.empty，已尝试连接则返回现有成功或失败结果；超时参数
使用正数 Duration。数据库读取事务结束后再进行网络连接，不以长事务包裹 SSH。
应用服务不读取部署模式、不访问 Host internal；在现有 SSH 基础设施配置中装配。
该步骤由用户手写完成。30 个契约、应用编排和配置专项测试通过，包含构造器空
依赖拒绝、零/负超时、主机不存在不连接、完整目标和超时传递、稳定失败保留、
依赖异常传播、断开和状态查询，以及通过公开门面建立真实回环 SSH 连接。
回环测试使用合成凭据解析器与 Host 公开门面替身，不等同于持久化全链路登录。

按用户偏好引入 Lombok 简化纯依赖构造器。根编译配置显式声明注解处理器，版本
沿用 Spring Boot 管理的 lombok.version，使用模块按需声明 provided 依赖。
SshSessionApplicationService 使用 RequiredArgsConstructor 与字段 NonNull，
构造器测试验证空依赖仍被拒绝；有资源初始化、转换或领域不变量的构造器保留显式实现。

第 1-6 节已在 Interfaces 中新增主机查询 Controller，调用 HostManagement
的列表和详情用例，并映射独立 HTTP 响应 DTO。只增加实际使用的 spring-webmvc 和
provided Lombok 依赖，版本由根继承的 Spring Boot 管理。不增加独立 API 模块、
额外领域服务或复制 Repository。路径为 GET /api/hosts 与 GET /api/hosts/{hostId}，
缺失主机返回 404，列表为空时返回 200 与空数组。六个真实 HTTP 集成测试通过，
使用公开应用门面准备临时 SQLite 数据，验证空列表、列表映射、中文详情、未知主机、
非法 UUID 和删除后 404，不访问其他模块 internal，也不创建凭据正文。

已新增 POST /api/hosts，使用 HostConfigurationRequest 与独立 CreateHostResponse。
Interfaces 按需增加 Spring Boot 管理的 spring-boot-starter-validation。请求格式
由 Bean Validation 校验，端口使用非空 Integer 区分遗漏与合法数值，凭据 UUID
和主机指纹必须提供，指纹格式与既有公开值对象一致。Controller 只转换 Command 并
调用 HostManagement.create，返回 201、新主机 UUID 和 Location，不查询后再构造响应。
不使用全局 IllegalArgumentException → 400 映射掩盖内部错误，不增加统一异常迁移。
27 个创建 HTTP 用例已通过，加上原有六个查询用例共 33 个，验证 201、Location、
中文与首尾空白规范化、创建后查询、必需字段遗漏/null/空白、端口范围、非法 UUID、
指纹格式及缺失/损坏 JSON 的 400，非法请求不改变既有配置。

已补 PUT 与 DELETE /api/hosts/{hostId}，将 CreateHostRequest 重命名为
HostConfigurationRequest，复用同一组字段与校验，分别提供
toCreateCommand 和 toUpdateCommand(HostId)，不复制两套相同请求约束。
PUT 是完整配置替换，DELETE 只删除配置；成功返回 204，不存在返回 404，删除
重复请求不产生副作用。Controller 仅调用 HostManagement.update/delete，不做
查询后再修改，不清理凭据或关闭会话。新增 13 个 HTTP 用例通过，连同创建查询共
46 个，验证字段完整替换、身份保留、重复更新、未知主机、非法请求保留原值、
删除后的查询与重复删除，以及其他配置不受影响。

已定义 Interfaces 的 SshSessionController 与独立
SessionStatusResponse。GET /api/ssh-sessions/{sessionId} 返回会话 UUID 和状态字符串，
未注册返回 404；DELETE 同一路径委托已有 disconnect，以固定五秒关闭等待返回
204，不存在时同样幂等返回 204。Controller 仅调用 Execution 公开门面，不查询
Host、不访问内部会话端口、不删除主机配置。当前会话门面只在 local-windows
Profile 下装配，Controller 使用相同 Profile，默认主机配置 API 不受影响；
不提前创建远程凭据装配。11 个 MockMvc 协议用例通过，真实扫描 Controller 并
注入公开会话门面替身，覆盖全部状态、404、非法 UUID、重复断开、关闭失败传播及
Profile 关闭时无路由；该测试不连接系统密钥链或真实 SSH。Modulith 与 ArchUnit
17 个边界检查通过。

用户已将 Host HTTP DTO 分入 host.request 与 host.response，本项目沿用该组织
方式。用户已将会话 Controller 移至 rest/ssh，SessionStatusResponse 移至
rest/ssh/response，package/import 已对齐。28 个会话协议和架构检查通过，未扩大
模块公开 API，也未改变已有 URL 或用例行为。

已新增 POST /api/ssh-sessions 与 ssh.request.ConnectSessionRequest，
仅接收非空主机 UUID，不接收凭据正文或前端自选会话 ID。Controller 生成新会话
标识，使用十秒网络、十秒认证等待，委托已有 SshSessionManagement.connect。
主机不存在返回 404；连接成功返回 201、既有 SessionStatusResponse 和 Location。
失败使用 ProblemDetail，固定安全 title/detail，携带现有 failure 名称及 sessionId
用于关联与清理，不输出原始异常。失败 HTTP 映射为：凭据不可用/指纹冲突 409，
远端认证拒绝 422，超时 504，目标不可达 502，客户端不可用 503，未预期失败 500。
这些是当前入口对既有结果的显式协议映射，不启动 ADR-0007 的整体迁移，也不捕获
全部异常转换为 400。Controller 保持 local-windows Profile，成功后客户端可按
Location 查询状态，关闭仍使用已有 DELETE。会话 MVC 协议测试现有 29 个，全部
通过，覆盖不同请求生成新 ID、201 与 Location、查询和断开、主机不存在、非法
JSON/UUID/null、全部七种失败的 HTTP 和 ProblemDetail 映射，以及未预期异常传播。
这些测试采用公开门面替身，不代表系统密钥链到 SSH 的完整 HTTP 登录已验收。

已在 Desktop 的 src/app/api/request.ts 提供基于 fetch 的 JSON 请求层，
以 ApiError 保存 HTTP 状态，不将后端 detail/message 直接作为界面文案；允许传入
AbortSignal，不自动重试或切换 Endpoint。src/features/host/host.api.ts 定义独立
HTTP 响应类型及列表/详情查询。Vite 的 /api
开发代理按用户环境指向 127.0.0.1:8081，后端端口也已由用户改为 8081；
VITE_API_BASE_URL 可显式覆盖非敏感 Endpoint。
空 base URL 仅服务当前同源开发联调，安装包 Endpoint 与 Java 生命周期尚未实现，
不能将 Vite 代理当成生产拓扑。npm run build 已通过，1420 代理与 8081 后端
均已验证返回 200 和空主机数组，PowerShell 空数组不显示内容不代表没有响应。

经用户授权，已将真实主机列表接入既有 Host Store 和侧边栏，并统一 AppShell、
TerminalPanel 对所选主机的读取，消除真实 ID 与演示 fixture 混用及终端回退到演示
主机。Store 保存内存列表、合法选择与加载状态，加载中拒绝重复请求以适应开发
StrictMode；成功保留仍存在的选择，否则选择首项或空标识，失败保留最近成功列表，
仅保存安全 HTTP 状态，不存储异常正文、不回退演示数据或其他 Endpoint。
当前只读取配置，不创建 SSH 会话，现有视图 HostItem.status 初始为 offline 并在
界面标为“未连接”，不能据配置存在宣称主机在线。顶栏只在真实连接标记为 online
时显示当前连接；终端移除演示命令输出，保留选择及未连接提示，交互能力留到 1-7。
新增加载、空列表、搜索无结果、HTTP/网络错误和刷新文案同时提供中英文。
本步由助手按用户授权直接执行，后续继续遵守教程模式。npm run build 通过；
npm test 的三个专项场景通过，覆盖请求去重、选择保留与清空、IPv6 地址展示、
配置未连接语义、HTTP/网络失败时保留列表及恢复，且状态不保存异常正文。
浏览器已核验真实空列表、刷新和中英文切换，未捕获控制台 error；非空及失败状态
当前由 Store 测试验证，未修改用户数据库构造界面数据。CRUD 表单、会话对接和
凭据正文入口仍待后续小步，第一章整体尚未完成。

经用户授权，已补齐 Desktop 主机写接口 createHost、updateHost、deleteHost。
创建与完整更新共用 HostConfigurationRequest，显式复用允许提交的响应字段类型；
创建读取 201 JSON 标识，更新、删除通过 requestVoid 接受 204，不解析空正文。
requestJson 与 requestVoid 共用私有请求函数，统一 Endpoint、请求头与状态检查；
不展示后端异常正文，不自动重试写入，也不隐式建立会话或删除凭据。
新增五个专项场景，覆盖请求方法与 JSON 正文、204、路径编码、HTTP 失败、网络
失败不重试、取消信号和 JSON 解析错误传播。npm test 共八个子场景通过（Node
统计含两个父测试为 10），npm run build 通过，保留既有约 500 kB 包体积提示。
本步使用模拟 fetch 响应验证，没有向用户数据库发送写请求；表单及实际写入联调
尚未完成，下一小步继续新增/编辑表单教程。

原文中的数据库凭据正文、默认加密密钥、持久化瞬时连接状态与关闭主机密钥校验
选项不进入 LinkSSH，继续遵守现有 ADR。原文的流程编排按项目约定放在 Application。
第二章暂不启动；其 2-1、2-2 标题已确认，正文仍待补充。

### 已完成基础与暂停的扩展

教程第 1-1 至 1-3 节已经完成，第 1-4 节的主机库表与持久化核心已完成。Host 聚合、持久化端口、
SQLite 首版迁移、Repository Adapter、Spring Boot 运行时装配、应用事务边界、
并发写入、失败恢复验证和 Credential Store Port 已经完成。ADR-0006 已接受，
确定由操作系统密钥链按凭据保存独立的 32 字节 DEK，并由 Java 使用 AES-256-GCM
加密版本化凭据文件。现已完成内部 DEK 存储契约、稳定失败异常、正文二进制编码和
首版 AES-GCM 文件编解码，并通过 38 个专项测试验证长度边界、格式拒绝、加密往返、
篡改拒绝、UUID 绑定和错误密钥失败。`AesGcmCredentialFileStore` 已加入文件读写、
同引用分段锁、原子替换、失败分类、内部异常链和脱敏操作日志，并在 Windows 真实
临时目录验证保存、更新、删除及部分失败恢复。文件 Adapter 专项测试现有 27 个用例，
Windows 上 25 个通过、2 个 POSIX 权限用例跳过，覆盖同引用操作串行化、不同锁分段
并行、更新各阶段失败保留旧密文/DEK、删除失败重试、密钥创建失败恢复及缺失密钥拒绝
覆盖。Windows Credential Manager DEK Adapter 已实现，专项测试包含真实密钥链、
新 JVM 读取和原生调用模拟，验证 DEK 生命周期、命名空间隔离、并发创建保护、错误
映射及读取原生缓冲区清零/释放。Bootstrap 和模块内部基础设施配置已完成首轮
装配验证，保存主机、凭据重启读取与 SSH 连接的完整应用链路仍待实现。
ADR-0007 的整体迁移独立排期，仅穿插处理
当前链路必需的诊断。POSIX 权限用例需在支持该权限模型的
平台执行；凭据目录单后端进程约束已由 Bootstrap 生命周期管理落实，其他数据
目录不自动获得同一保证。
装配先在 Execution 内部定义 Profile 配置，再由 Bootstrap 注入中立的 Path Bean
与命名空间属性。Execution 的配置声明实际使用的 spring-context 依赖，版本由
根 Spring Boot 父 POM 管理，保持 Bootstrap 不直接引用其他模块 internal 类型。
ADR-0008 的本地文件安全复用已落实，local-storage 模块及 Bootstrap、Execution
两个消费者已完成迁移与首轮目录装配、生命周期验收。
local-storage 模块已完成首轮 Windows 验证：8 个测试中 7 个通过、1 个 POSIX
用例跳过，包含真实跨进程锁竞争；已修正新建目录所有者与非阻塞取锁问题。
Bootstrap 已声明 local-storage 依赖并委托目录准备与锁生命周期，通过 Profile、
容器关闭释放锁、双容器竞争测试。ArchUnit 已限制技术模块的调用方与反向依赖，
Modulith 已验证 localstorage 模块识别及现有边界。Execution 已完成文件权限实现
迁移，保留非法目录类型的失败分类及原有并发、原子替换和故障恢复行为。文件专项
现有 27 个用例，Windows 上 25 个通过、2 个 POSIX 用例跳过；新增校验初始化和
保存、解析、删除在目录 ACL 变宽后拒绝访问，原密文与 DEK 保持不变。
Execution 配置集成测试已验证真实 Windows 密钥链与加密文件的 Spring 装配、
只读和读写端口指向同一 Bean、容器重建后读取及双资源幂等删除。该测试由夹具提供
符合 Bootstrap 契约的目录与锁，不等同于操作系统重启、新 JVM 全链路或 SSH 登录。
SshSessionConfiguration 已在 local-windows Profile 下装配现有 SSH 会话 Adapter，
由 Spring 调用 start/close。四个专项用例验证 Profile 未启用时不装配、缺少解析器
时明确启动失败、客户端先于可关闭解析器销毁，以及真实回环 SSH 会话在关闭容器后
释放并拒绝再次连接。测试采用运行时合成凭据和固定主机指纹，不访问个人服务器；
凭据目录释放由 Bootstrap 的独立生命周期测试覆盖，尚未完成全装配关闭顺序验收。
第一章所需的主机、凭据与 SSH 最小应用链路随 1-5、1-6 推进，其余扩展仍暂停。
本次模块回归曾观察到 MINA SSHD 关闭期间后台线程报告 `Executor has been shut down`，
测试及随后完整构建仍通过。该关闭竞争需在 SSH 生命周期回归中跟踪，不作为凭据
文件并发及故障恢复已覆盖的范围。
原教程中
把密码、私钥、瞬时连接状态、可关闭的主机密钥校验和启动命令放入连接配置表的
做法不进入 LinkSSH。

ADR-0005 要求后续实现同时适配自包含桌面和远程服务部署。业务模块与公开 API
不感知部署模式；桌面本地模式使用 Tauri 管理 Java 后端、精简 Java Runtime、
SQLite 和操作系统密钥链，远程模式连接独立 LinkSSH Server。首期不实现本地与
远程数据同步，也不提前维护第二种数据库适配器。

桌面端与后端位于同一 Git 仓库，但保持独立的 npm、Cargo 和 Tauri 构建体系；
`linkssh-desktop` 不加入 Maven Reactor。

## 12. 完成定义

一个任务只有同时满足以下条件才算完成：

- 代码能够编译
- 自动化测试通过
- 架构测试通过
- 没有引入非法模块依赖
- 没有提交密钥或本地配置
- 相关规划或 ADR 已更新
- README 或模块说明已同步
- 有可重复执行的验证命令

## 13. 规划变更流程

任何超出当前范围的改动必须按以下顺序进行：

1. 提出具体业务需求。
2. 检查是否属于现有限界上下文。
3. 评估是否真的需要新模块。
4. 编写 ADR。
5. 更新本文件的范围、模块或里程碑。
6. 再进行代码修改。
7. 在变更记录中登记。

禁止先写代码、后补架构理由。

## 14. 变更记录

| 日期 | 版本 | 变更 |
|---|---|---|
| 2026-12-17 | 1.35 | 经授权补齐前端主机写接口及 204 处理，新增五个专项场景通过，待表单与实际写入联调 |
| 2026-12-16 | 1.34 | 经授权接入真实主机列表、选择同步与中英文状态，构建及三个专项场景通过，浏览器核验空列表和刷新 |
| 2026-12-16 | 1.33 | 前端请求层及 8081 开发代理已核验，推进真实列表 Store、选择同步与中英文加载状态 |
| 2026-12-16 | 1.32 | 会话协议 29 个用例通过，开始 1-6 前端请求层、Vite 开发代理和主机查询 API |
| 2026-12-16 | 1.31 | 会话目录对齐并通过 28 个协议与架构检查，确定建立连接 POST 的输入、成功和安全失败响应 |
| 2026-12-16 | 1.30 | 会话状态与断开的 11 个 MVC 用例通过，登记用户 DTO 分包及待对齐的会话物理目录 |
| 2026-12-16 | 1.29 | 主机 CRUD 共 46 个 HTTP 验证通过，推进独立 SSH 会话状态与幂等断开接口 |
| 2026-12-16 | 1.28 | 主机创建与查询共 33 个真实 HTTP 用例通过；推进共享配置请求及修改、删除接口 |
| 2026-12-16 | 1.27 | 完成主机列表与详情的六个真实 HTTP 验证，推进 1-6 创建配置接口与请求校验 |
| 2026-12-16 | 1.26 | 验证 Lombok 构造器及公开 SSH 会话用例，30 个专项测试通过；开始 1-6 主机查询 HTTP 适配 |
| 2026-12-16 | 1.25 | 完成主机配置删除及九个专项测试，Host 90 个测试通过；推进 1-5 公开 SSH 会话应用门面 |
| 2026-12-16 | 1.24 | 按用户最新要求回到第一章，核对 1-5 正文并登记 1-5 至 1-7 验收缺口，先补齐主机配置删除用例 |
| 2026-12-16 | 1.23 | 按用户要求暂停扩展并转入原教程第二章，确认 2-1、2-2 标题，等待 2-1 正文后开始章节教学 |
| 2026-12-16 | 1.22 | 完成 SSH 会话 Adapter 的 Spring 启停装配，验证 Profile、缺失依赖、客户端销毁顺序和真实回环会话关闭 |
| 2026-12-16 | 1.21 | 完成 local-storage 两个消费者迁移、架构与生命周期校验，并验证 Windows 凭据 Spring 装配和容器重建后读取 |
| 2026-12-16 | 1.20 | 接受 ADR-0008，提取 local-storage 技术模块，复用所有者文件权限与目录独占锁 |
| 2026-12-16 | 1.19 | 明确模块内凭据 Bean 配置与 Bootstrap 目录生命周期分工，通过中立输入保持 internal 封装 |
| 2026-12-16 | 1.18 | 完成 Windows Credential Manager DEK Adapter，并建立真实密钥链、新 JVM 读取、原生错误及内存释放专项测试 |
| 2026-12-16 | 1.17 | 将日志异常迁移独立排期，完成文件存储并发及故障恢复验收，独立标记第 1-4 节核心完成并推进 Windows DEK 与重启连接链路 |
| 2026-12-16 | 1.16 | 扩充 ADR-0007 的八项执行约定，明确静态校验局限、中断恢复、脱敏预算、错误码兼容与审计失败一致性 |
| 2026-12-15 | 1.15 | 提出 ADR-0007，整体规划上下文失败契约、统一协议错误、日志与诊断责任、关联 ID 和分阶段迁移 |
| 2026-12-15 | 1.14 | 为本地凭据存储加入失败分类、异常链及 SLF4J 脱敏操作日志，修正权限判断与临时文件权限，补充真实文件及诊断测试 |
| 2026-12-15 | 1.13 | 完成凭据正文与 AES-GCM 文件编解码，通过 38 个专项测试，下一步实现文件存储与跨资源故障处理 |
| 2026-12-15 | 1.12 | 接受 ADR-0006，确定每凭据独立 DEK、操作系统密钥链与 AES-256-GCM 凭据文件的混合存储架构 |
| 2026-12-15 | 1.11 | 提出 ADR-0006，选择平台专用凭据 Adapter，并以 Windows 当前用户 DPAPI 作为首个实现 |
| 2026-12-15 | 1.10 | 在 Execution 定义可替换的 SSH Credential Store Port，并以只读解析与写管理接口隔离最小权限 |
| 2026-12-14 | 1.9 | 完成 Host Repository 并发写入、写锁超时与释放后恢复测试，并记录同一 Host 后写覆盖风险 |
| 2026-12-14 | 1.8 | 建立 Host 应用服务事务边界，验证写事务、只读事务及持久化异常回滚语义 |
| 2026-12-14 | 1.7 | 完成 Host SQLite Repository Adapter、Spring Boot 数据源与 Flyway 装配，并通过真实 SQLite 及公开应用用例验证 |
| 2026-12-14 | 1.6 | 完成 Host SQLite 首版表结构、Flyway 迁移与约束集成测试，固化迁移版本全库唯一规则 |
| 2026-12-14 | 1.5 | 固化业务模块目录与内聚应用门面约定，补充 Host 模块导航，并完成主机管理内存用例 |
| 2026-11-18 | 1.4 | 接受 ADR-0005，确立自包含桌面与远程服务双部署拓扑，并以 SQLite 规划本地主机配置持久化 |
| 2026-11-18 | 1.3 | 完成教程第 1-3 节，交付安全 SSH 会话适配器、并发与资源释放验证及真实服务器冒烟说明 |
| 2026-11-18 | 1.2 | 接受 ADR-0004，将代码智能体划入未来独立 LinkCode 仓库，LinkSSH 保持 SSH 与运维边界 |
| 2026-11-17 | 1.1 | 开始教程第 1-3 节，以 ADR-0003 确立 Apache MINA SSHD 与安全连接边界 |
| 2026-11-17 | 1.0 | 完成教程第 1-2 节，多面板 UI、主题、国际化、设置与 Tauri 交互通过验收 |
| 2026-11-17 | 0.9 | 将简体中文与英文国际化纳入桌面端基础设施，并以 ADR-0002 固化实现边界 |
| 2026-11-17 | 0.8 | 开始教程第 1-2 节，增加桌面端多面板界面与四主题系统迭代 |
| 2026-11-16 | 0.7 | 完成教程第 1-1 节，前后端工程、静态 UI、状态管理与全量构建均通过验收 |
| 2026-11-16 | 0.6 | 确定以 shadcn/ui Dashboard 为主要视觉基线，并以 Codex Proxy RS 作为辅助参考 |
| 2026-11-16 | 0.5 | 增加 P0.2 桌面端静态界面骨架，限定 UI 教程练习范围 |
| 2026-11-16 | 0.4 | 增加 P0.1 桌面端基础工程，明确前后端同仓库、独立构建 |
| 2026-11-16 | 0.3 | 完成 P0 工程骨架、模块验证、ArchUnit 架构守卫及统一代码和构建规范 |
| 2026-11-16 | 0.2 | 统一 AI 项目命名空间，并确立 `${revision}` 与 Flatten Maven Plugin 版本策略 |
| 2026-11-16 | 0.1 | 建立项目规划、范围、模块边界和迭代路线 |
