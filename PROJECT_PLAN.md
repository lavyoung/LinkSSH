# LinkSSH 项目规划

> 本文件是 LinkSSH 项目范围、架构和迭代计划的唯一事实来源。
> 所有功能开发和架构调整必须符合本文件；发生方向变化时，应先修改规划或新增 ADR，再修改代码。

> 默认按教程协作：业务代码由用户手写，助手核验并维护文档；明确授权执行时只处理
> 当前步骤。设计决策不表示相应功能已经实现，现行教程目标和顺序见第 11 节。

## 1. 文档状态

- 状态：Active
- 规划版本：2.190
- 最后更新：2026-12-14
- 本轮协作范围：用户授权执行当前 Tauri 桥接块，落地受控命令与连接任务所有者：
  接入前占额、观察真实任务结果、窗口销毁与退出统一停止。沿用 ADR-0018，
  复用 uuid/v4 和 Tauri 的开发测试能力；命令注册表在生产与测试中共用。
  修改范围限于本步 Rust 桥接、测试及文档，不扩展至 xterm.js 或 Java 停机预算。
- 当前阶段：第一章 1-6 已验收，1-7 的 Execution Shell/PTY 与打开/关闭 HTTP 已具备；
  页面终端尚未接通，第一章与 AI MVP 均未完成。现行交付顺序只在第 11 节维护。
- 当前设计：HTTP 生命周期与 WebSocket 实时数据保持不变，复用现有协议和 Codec，
  按 [ADR-0018](docs/adr/0018-websocket-terminal-simplification.md) 收拢重复运行与清理职责。
- 当前代码：Stream 统一持有运行与关闭事实，Registry 只做有界登记；HTTP 生命周期
  与实际 WS 字节输入、输出 ACK、resize、心跳和回收已接通，随 desktop-local 自动
  装配。Tauri 四个受控命令、原生有界连接表和退出接线已落地，xterm.js 与前端
  协议编排仍待接线，页面交互验收不能由 Rust IPC 或后端回环替代。
- 最近代码验证：Java 21 全量 clean verify 共 1275 项，零失败和错误、3 项平台条件跳过，
  包含十五项 ArchUnit、两项 Modulith，十份消费 POM 无未解析 revision。旧结构测试
  随内部接口移除或迁移，安全规则继续以实际公开入口与运行行为验证。
- 后端最近验证范围：正式运行层测试覆盖 READY、原始字节、单块窗口、精确 ACK、resize、
  EOF、身份失效、心跳、取消后的实际退出、并发关闭与清理失败。真实 Tomcat/Spring
  WS 到生产 MINA 通道的 SSH 回环通过，并使用实际本地认证过滤器验证 401/403 与
  可信身份。SSH 使用内存临时公钥认证并固定校验主机公钥；Shell 仅回显合成字节，
  不执行 OS 命令。容器慢发送、真实主机交互及桌面联合停机仍待验收。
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

按 ADR-0014 将本地桌面通用装配统一为 `desktop-local`，原生 DEK Adapter 在
Execution 基础设施配置中按真实平台集中选择；文件加密、凭据用例、SSH、终端和
HTTP 适配不复制平台实现。Bootstrap 继续管理目录与生命周期，未支持的平台
明确拒绝启动，无弱保护回退。该装配调整已通过 Windows 回归，不代表 macOS
支持；随后回到 1-7 G 的传输协议比较与 ADR，不扩展远程认证或 macOS Adapter。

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
- README 维护当前技术说明，不记录手写归属、对话过程、教程小步或逐轮测试数量；
  范围、进度和完成定义只在本规划维护，决策与验收通过 ADR 和专题文档引用。
  实现变化时改写失效内容，不累积矛盾历史，细则见代码与构建规范第 1.1 节。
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

状态：双制品边界、Windows 便携 ZIP 与一体版正常退出已验收；安装器、无 JDK 独立环境及远程完整验收未完成，暂不占用第一章功能主线

- [x] 接受 ADR-0005，确定自包含桌面与远程服务双部署拓扑
- [x] 接受 ADR-0010，明确构建时选择一体包或纯客户端包
- [x] 落实两套打包配置、资源检查及原生模块条件编译
- [x] 建立统一 API Endpoint：一体包发现本地地址，纯客户端读取外部服务配置
- [x] 一体包受控启动、就绪检测及无活动 SSH 任务时的正常优雅关闭实测
- [ ] 后端持续健康监测、活动任务排空及原生崩溃恢复验收
- [x] 使用精简 Java 21 Runtime 和后端制品生成 Windows 一体便携 ZIP
- [ ] 使用精简 Java 21 Runtime 和后端制品生成自包含安装包
- [x] 本地后端使用环回随机端口和短生命周期会话认证
- [x] 本地会话失效后的统一提示、操作禁用及不重放写请求的最小处理（模拟 IPC/HTTP 与浏览器验收）
- [ ] 收紧 Tauri CSP 和 Capability
- [ ] 验证无 JDK、无外部数据库和无 LinkSSH 服务环境下的桌面启动
- [ ] 验证远程模式不启动本地后端并复用相同 API 契约

两种拓扑共享同一业务模块，不维护两套领域实现。构建时选择 bundled 一体包或
client 纯客户端包。一体包包含 Java 后端与 Runtime，只允许其受控环回地址；
纯客户端包没有后端 JAR、Runtime 或本地后端启动代码，连接外部配置的服务端。
不提供页面模式切换，失败不得切换另一种拓扑或自动合并数据。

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

本节是唯一现行教程进度与执行顺序。后文历史记录中的“下一步”仅代表当时的
安排，不覆盖本节。2026-12-18 已重新核对 Downloads 中原教程 1-1 至 1-7 的
HTML，以及总目录中第二章标题。本文对原教程只做目标归纳，不复制课程源码；
DDD、MINA、SQLite、凭据保护和双部署拓扑沿用已批准 ADR。

### 推进原则：教程目标与工程方案分别管控

教程用于确定功能目标、阶段依赖和可见验收结果，LinkSSH 的技术方案依据真实
需求、工程实践与既有 ADR 选择。无需照搬原文的库、数据库、分层、协议或源码。
例如现有 MINA、SQLite、模块化 DDD 和本地凭据保护继续保留，不为贴合教程重做。
前瞻性体现在稳定业务契约、模块边界、资源所有权和可替换适配器，同时只实现
当前真实使用的能力；不提前建设尚无调用方的模块、框架或通用抽象。

每个功能阶段先明确验收场景，再评估方案的安全性、本地/远程双部署适用性、
可读性、维护成本、性能和迁移成本。重要技术选择在实施前记录 ADR，说明选型
收益及代价；不因原教程采用某方案而直接认定其最优，也不只凭“更新/更流行”
决定替换。工程适配可以调整实现方式，新增前置任务必须说明它阻塞哪条当前
验收场景，并同步本表；不能不断扩大范围而推迟真实连接、终端和 AI 的交付。

### 首版收敛方案与接下来的完整交付块

首版保留 HTTP 生命周期与 WebSocket 实时数据，继续复用既有协议、Codec 与受控
原生桥接。按 [ADR-0018](docs/adr/0018-websocket-terminal-simplification.md) 收拢实现：
每条流一个运行所有者，登记不重复包装业务状态，清理只有一个入口和一份结果。
保留 xterm.js 消费后的 OUTPUT_ACK、单块背压及实际退出，不另建窗口服务、
任务票据或结果框架，不把收敛解释为替换或推迟 WebSocket。

1. 后端集中收拢 Connection、TaskPolicy、关闭包装和独立清理任务表的重复职责，
   同步实际 WS 输入/输出循环、READY/ACK、尺寸与关闭。复用现有 Execution 和协议，
   迁移行为测试；完成标准是数据可进出真实回环 Shell，慢消费和断开可回收，
   不把创建单个组件或字段作为交付结果。
2. 受控原生 WebSocket 桥接连接 xterm.js，直接完成页面输入 pwd、ls 并看到输出，
   同时接方向键、Tab、Ctrl+C、resize 与退出；桥接仅承担认证、目标和有限数据投递。
3. 验收 top、面板切换、EOF、断开重连、慢消费、身份失效、窗口退出及两种桌面制品，
   记录第一章完成；再进入最小 Spring AI 工具调用与 AI UI。

新增抽象必须能说明当前哪条验收场景无法用已有代码或框架完成。没有当前调用方
和验收场景就不创建；不以预想远程高吞吐、多消费者或未来代码项目推迟首版交付。

本轮已按授权替换后端运行链路：Stream 独占原始连接、输入/输出任务、有界
输入槽、ACK 位置、心跳和本轮关闭结果；Registry 仅保留一份有界操作登记，按终端
查询同一对象；Service 固定注入依赖并编排实际操作，移除 TaskPolicy、Connection、
CloseAttempt/CloseWaiter 和独立 CleanupCoordinator。复用现有 Codec、任务配置与
诊断，增加受控 WS 路由配置，同步 HTTP 打开/关闭、握手、Handler 和生命周期。
旧 CleanupCoordinator 与 StreamState 已移除，正式测试已集中迁移，不保留未发布
内部接口兼容层。仅验证旧组件交接的测试随结构删除，身份、窗口和回收规则继续覆盖。

正式运行层与真实网络回环已验证 READY、原始按键字节、输入确认、输出消费前不推进
read、精确 ACK、resize、EOF、身份失效及断连回收，实际认证过滤器和全量构建通过。
实际网络回环验证原始字节回显而非远端命令语义；容器慢发送、真实主机、联合停机与
桌面双制品仍待验收。数据路由与生命周期统一随 desktop-local 装配，不增加独立
功能开关。下一块为最小受控 Tauri WS 桥接与 xterm.js 接线。

桌面终端 HTTP API 已由用户手写并通过 npm build；open/close 复用现有统一请求层，
不发送凭据、调用者或客户端预算，不自动重放打开请求；关闭只接受后端 terminalId，
成功 204 不解析正文，保留父 SSH 连接。

当前教学步骤为原生握手：BackendEndpoint 派生固定流路由并保留制品主机、端口与
部署前缀；terminal_websocket 使用 tokio-tungstenite 0.30、Tokio net/time 和 uuid，
设置受控 Origin、敏感认证头与现有子协议，限制消息和写缓冲，整个握手共用十秒
预算。只提供 crate 内连接函数，不接收 WebView 任意地址或请求头，不启用通用
插件权限。HTTP 成功与握手成功都不代表收到 READY 或页面已经可以输入命令。

隔离 Rust 参考在 bundled-backend 与无该 feature 两种组合下各六项检查通过，覆盖
目标派生、非法标识、真实回环请求头、消息配置、子协议及重定向拒绝。参考以 url
对 tauri::Url 的同类型重导出进行编译，未进行真实 Tauri 组合构建、WSS 证书联调或
macOS 验收。用户已写入握手源码和依赖，Cargo.lock 已包含 tokio-tungstenite；
实际 locked/offline Cargo check 的两种 feature 组合通过，上一轮环境阻塞已解除。

当前教学准备在现有认证类型中增加消费式 HeaderValue 转换，标记敏感头并保留
原有 HTTP 序列化；lib.rs 统一读取原生认证，在状态锁释放后从可信窗口取得 Origin
并调用现有握手。纯客户端尚无远程认证时明确返回 Unsupported，自定义协议导致
opaque Origin 时明确失败，不伪装为支持 macOS。内部握手保留原始 io::Error，不把
原始 socket 直接作为 IPC 响应。用户已写入认证接线，实际两种 feature 的 Cargo
check 通过；仓库外参考的认证转换/序列化检查分别三项与两项通过，仍未进行窗口联调。

用户已写入 terminal_connection.rs，并通过实际双 feature locked/offline 编译：
一条连接一个运行循环，真实 socket 和
接入许可归连接所有；可克隆 TerminalSender 只持有有界发送、确认及关闭信号。
循环自身不 spawn 隐藏任务，调用方必须持有 run 的任务并观察最终 io::Result。
输出与控制各一个 IPC 在途包，控制额外最多十五条；消费确认有独立有界入口，
不会排在正文写入后。关闭只发请求，socket 和循环结束后才释放许可。

复用 futures-util 的 SinkExt/StreamExt，并显式开启 Tokio sync/macros。消息上限
统一由已有 terminal_websocket 导出，避免在连接中复制。原生消费编号不同于 WS
offset；页面先确认 IPC 输出投递，再发送原 WS OUTPUT_ACK，仍须等待 xterm.js
write 回调。当前采用有界 JSON IPC 包，序列化有额外开销，不能把正文限额视为
端到端内存总量；是否改用 Raw 后续依据实测，不提前引入新的二进制 IPC 协议。

完整参考在仓库外实际 Tauri 两种 feature 下编译，十项检查通过（含真实 WS 回环），
覆盖字节、独立窗口、旧确认、队列上限、消费期限及实际退出。该回环是 Rust 本地
对端与 Channel::new 回调，不替代真实 WebView/Java 联合验证；项目生产文件和
Cargo 未由助手修改。

用户授权执行后，terminal_connections.rs 与 lib.rs 接线已经落地：一个有界原生连接表
保存发送端和真实任务完成结果，复用 futures-util Shared；打开前占额，握手和运行
共同受限。四个 IPC 仅接受终端/连接标识、受限正文和消费确认，不接受 URL、请求头
或认证。启用既有 uuid 的 v4 feature 生成原生连接与诊断标识，不引入新依赖组件。
窗口销毁停止接入，ExitRequested 异步等待原生任务，再由阻塞任务调用既有 Java
关闭入口，避免主事件线程同步等待。原生等待十五秒与既有 Java 十秒仅为本块接线，
不等于 ADR-0016 的 Java 二十秒/原生三十秒联合预算已经落实或验收。

项目实际两种 feature 的十五项原生检查分别通过，包括真实 WS 字节、握手占额/取消、
并发关闭、取消关闭等待者、自然结束条目回收、旧原生标识隔离及共享故障 errorId。
Tauri MockRuntime 使用生产命令注册表，验证四个入口的主窗口限制、实际发送/确认/
关闭及无认证时拒绝打开；捕获诊断未出现模拟秘密标记。原生诊断仅记录固定分类与
受限边界调用栈，不宣称拥有 Java 式原始异常栈。Windows/MSVC 补齐同源清单，
解决 MockRuntime 测试程序加载时缺少 Common Controls v6 的 0xc0000139；未更改
Capability、远程认证、平台支持或数据库。两种 feature 的 locked/offline check 与
调试应用实际链接通过，交付配置检查与十二项打包守卫检查通过；没有重新生成发布包。
真实 WebView、READY/业务协议、xterm.js 以及联合停机仍待装配验收，第一章状态不变。

**结论：1-6 已完成当前功能验收，下一步为 1-7；第一章尚未完成，AI MVP 属于 2-1/2-2。**

| 原教程节次与标题                  | 当前结果               | 完成判据或剩余缺口                                                                               |
|-----------------------------------|------------------------|--------------------------------------------------------------------------------------------------|
| 1-1 初始化工程搭建                | 已验收                 | 前后端工程、构建及架构基线完成                                                                   |
| 1-2 UI 界面设计与实现             | 已验收                 | 布局、主题、设置和国际化；终端与 AI 面板仅为界面，不能视为功能完成                               |
| 1-3 SSH连接云服务器               | 后端基础已验收         | 安全 SSH Adapter 与会话基础完成，不等同桌面可输入 IP 登录                                        |
| 1-4 ssh连接配置库表设计           | 核心已验收             | 主机 SQLite 持久化完成，凭据按引用存储                                                           |
| 1-5 连接SSH简单领域设计           | 核心用例已验收         | 配置 CRUD、会话连接/断开/状态用例与测试完成                                                      |
| 1-6 UI接口对接SSH连接操作         | 已验收                 | 用户真实页面正常流程与取消信任通过；错误密码、目标变更、失败映射由隔离自动化验证，范围见验收记录 |
| 1-7 SSH命令处理                   | 当前，后端 WS 已接通   | 后端流与 MINA 回环通过；继续 Tauri WS 桥接、xterm.js 输入/输出/resize 和桌面联合验收             |
| 2-1 引入Tool，做最小MVP版本智能体 | 未开始，目录标题已确认 | 第一章验收后阅读正文，按项目安全边界接模型与受治理 SSH 工具                                      |
| 2-2 最小MVP版本，UI对接           | 未开始，目录标题已确认 | 按正文接 AI 面板、会话与工具结果，真实 UI 对话验收                                               |

### 固定执行顺序：先收尾 1-6，再 1-7，再 AI MVP

以下是 LinkSSH 对原节次的实施子任务，不是新增课程章节。每块完成即更新本表，
下一次“继续”只推进首个未完成项，不临时切换到其他扩展。

| 顺序 | 归属               | 要交付的完整功能块             | 完成标准                                                                                                                        | 状态                                                                |
|------|--------------------|--------------------------------|---------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------|
| A    | 1-6 的本地入口适配 | 本地 API 会话失效最小处理      | 本地认证失效显示中英文提示，禁用依赖该会话的操作，提示重启恢复；不自动重放写请求；远程 401 不误当作本地会话失效                 | 已完成，模拟 IPC/HTTP 与浏览器验收                                  |
| B    | 1-6                | 密码与主机信任的受控 HTTP 入口 | 先统一 REST 问题响应与调用者适配；复用现有 SshCredentialManagement/SshHostKeyManagement；认证、请求绑定、失败及秘密清理验证通过 | 已完成，认证/协议及替身应用回归通过                                 |
| C    | 1-6                | 前端密码录入与首次指纹确认     | 输入 IP/端口/用户名/密码；用户无需 UUID 或手填指纹；确认前不登录，秘密不进入 Store/日志/持久化偏好                              | 已完成，真实连接及取消信任用户验收、失败路径自动回归通过            |
| D    | 1-6                | 连接/断开/状态及主机删除交互   | 调用现有会话 API，区分配置与运行会话，展示连接中/已连接/失败/断开；不把保存配置当作登录成功                                     | 已完成，真实连接/查询/断开/删除主流程通过用户验收                   |
| E    | 1-6 验收           | 真实服务器完整连接闭环         | 新建配置→录入密码→确认指纹→登录成功→查询状态→断开；验证错误密码、拒绝信任、目标变更及配置持久化                                 | 已完成，用户正常流程及取消信任 + 隔离异常路径自动验证               |
| F    | 1-7                | 后端交互终端                   | 通过现有 SSH 会话打开 Shell/PTY，建立打开、输入、输出、resize、关闭契约；传输留在入站适配层，并落实归属、输出和资源限制         | 已完成当前验收：端口、生命周期、Spring 装配及真实回环通过           |
| G    | 1-7                | xterm.js 与 WebSocket 对接     | 按 ADR-0015/0016 协议和 ADR-0018 职责收敛完成真实输入/输出、ACK、尺寸、心跳与有界清理；不自动重放输入                           | 既有协议、流和任务能力已具备；职责待收敛，WS 读写及 xterm.js 待接入 |
| H    | 第一章验收         | 真实终端操作                   | pwd、ls、方向键、Tab、Ctrl+C、top、resize、断开与重连验证通过，记录第一章完成                                                   | 待 G                                                                |
| I    | 2-1                | Tool 与最小 Agent MVP          | 先核对该节正文；接 Spring AI 与受授权/治理约束的 SSH 工具，完成模型到真实工具结果的闭环                                         | 待 H 及正文                                                         |
| J    | 2-2                | AI UI 对接                     | 先核对该节正文；从右侧 AI 面板发送请求、展示模型与工具结果，完成真实交互验收                                                    | 待 I 及正文                                                         |

A 的当前手写块仅修改 request.ts：ApiError 保留 status，增加可选稳定 code 和
localSessionRejected 标记。只从 application/problem+json 中提取格式受限的 code，
最多读取八 KiB，空/非法/超限正文退化为状态码错误，不存储 message/detail/正文。
本地认证失效的判定同时要求当前请求确实使用原生本地令牌、HTTP 401 及
LOCAL_API.UNAUTHORIZED，不将其单独命名为“已过期”，也不误判远程 401。
保留取消传播、204、禁止重定向、临时认证清理与写请求不重放。该块已由用户完成，
新增六项测试通过，相关二十一项通过，前端构建通过。测试覆盖本地/远程与不同
状态/码值组合、未知码保留、非法正文降级、分段 UTF-8、八 KiB 边界和超限取消、
正文读取失败和读取期间取消，验证不保留后端详情、不重放写请求及认证清理。
下一手写块为 local-api-session.store.ts，复用 Zustand 保存单向 rejected 状态，
并提供本地拦截异常与检查函数。npm test 全部六十项通过。
初始 false 只表示尚未观察到拒绝，不证明已认证。
不持有令牌、原始错误或持久化数据，不提供 reset 或自动恢复；应用重启重新初始化。
该状态已由用户完成，新增三项测试及前端构建通过，覆盖初始未拒绝、同实例共享、
重复拒绝仅通知一次、客户端异常不伪造 HTTP 状态及新实例不继承旧状态。
npm test 全部六十三项通过，保留既有前端包体提示。
request.ts 已由用户接入入口、等待 Endpoint 后及等待认证后的检查，收到明确
拒绝时标记状态并传播原 ApiError。新增五项测试通过，相关二十九项及构建通过，
npm test 共六十八项全部通过：
首次拒绝后不再领取地址/认证或发送写请求；等待地址、等待认证期间失效阻止
发送；已发送请求保留成功结果且不恢复失效状态；取消优先传播。原错误码矩阵
通过测试夹具隔离状态，未增加生产 reset；远程 401 和未知码仍不标记本地失效。
下一手写块为 app/LocalApiSessionNotice.tsx，订阅现有状态，拒绝后展示标题和
说明，使用父组件提供的翻译文本；不新增重试/重置或原生进程控制入口。此块
先创建组件，随后在 AppShell 挂载、添加中英文资源并禁用主机写入等相关操作。
A 尚未完成，等待 UI 接入与验收，不推进凭据录入。
提示组件已由用户创建。下一手写块收拢六个现有文件的 UI 接入：AppShell 挂载
提示、中英文资源新增 localApiSession、HostSidebar 禁用刷新/新增/编辑且保留
本地浏览、Dialog 失效时保留草稿并给模态内提示、Form 独立 disabled 参数禁用
字段与保存而不禁用取消。提交函数再次检查即时状态；不把失效当作 pending，
不声称已经提交的保存被取消。保存中关闭限制沿用原行为。
六份完整文件级参考代码保存在忽略的 target/tutorial-session-ui-77fc7fc6-f277-
4674-a249-da65ccc53096 中。使用内存覆盖运行项目 TypeScript 检查，参考代码
全部通过；生产源码未应用，用户尚待手写，UI 行为和真实页面尚未验收。

用户随后授权助手直接执行这六处 UI 接入，现已落地，保留用户已有请求层与
Store。构建通过；浏览器使用隔离 Vite 页面、模拟 IPC 和合成 HTTP 401，核验
全局中文提示、切换英文、刷新/新增/编辑禁用、本地搜索可用；编辑中拒绝后草稿
保留、字段/保存禁用、取消与关闭可用；取消回到全局提示，主题仍可切换。
测试页面禁止真实业务写入，不连接后端、SSH、数据库或密钥链；临时服务已停止。
新增双语表单回归九项（含父测试）通过，npm test 全部七十七项通过，npm run
build 通过（保留既有包体提示），git diff --check 通过；覆盖 pending/rejected 的四种组合，
保证保存中关闭限制与会话拒绝禁用互不混用。A 的最小功能验收完成，B 是下一
固定任务；没有实施自动轮换，没有实等三十分钟过期或重新打包桌面制品。

B 的首次信任 HTTP 数据契约已由用户手写：
rest.ssh.response.HostKeyChallengeResponse 将 Execution 公开 Challenge 转为
扁平展示数据；rest.ssh.request.ConfirmHostKeyRequest 只接收 confirmationId。
两者覆盖 toString，避免默认文本输出确认标识。Java 21 下执行
mvn -pl linkssh-interfaces -am compile 已通过。
下一手写块为 SshHostKeyController 的确认路由：POST
/api/hosts/{hostId}/host-key/confirm，仅在 local-windows 启用，从已认证 Principal
获取会话 UUID，以路径 hostId 和请求 confirmationId 调用公开 confirm 用例。
成功 204，不存在 404，无效确认、目标变化或公钥冲突 409；缺失或无效会话身份
拒绝为 401。响应 no-store；存储等未知异常保留原始链向上传播，不误映射为
400 或确认成功。不接受客户端指纹或 callerSessionId，也不自动覆盖已有信任。
会话 MVC 测试改为只扫描其实际验证的 SshSessionController，避免新 Controller
使测试夹具被迫装配无关用例。本次未创建 Controller 生产文件；确认路由待手写，
公钥探测路由及其超时、中断、诊断映射和凭据入口仍待交付，B 尚未完成。
本轮运行 mvn -pl linkssh-bootstrap -am
"-Dtest=SshSessionHttpTest,ArchitectureTest" "-Dsurefire.failIfNoSpecifiedTests=false"
test 通过：会话协议 30 项、ArchUnit 15 项，共 45 项。该结果验证现有代码和
测试扫描范围调整，不代表待手写确认 Controller 已通过 HTTP 验证。

用户已开始手写确认 Controller，当前尚缺 PostMapping、空身份的受控拒绝，且
成功分支 no-cache 会覆盖本地过滤器的 no-store。本次核验不得按代码能编译将
接口标记为完成；上述为当前明确缺口，修复并验证前不继续增加探测路由。

用户明确要求统一可复用组件并控制维护风险，允许工具类、组合和抽象父类。
执行 ADR-0011：先实现 Interfaces 内 HttpProblems 并同步收拢会话/主机信任的
问题响应，再收拢 CallerSession 与 MVC 身份解析和实际需要的异常映射，修复
当前确认入口，随后恢复任务 B 的探测及凭据入口。Controller 保留用例特有的
HTTP 映射；不复制缓存/认证策略，不跨模块调用 internal，不强制创建父 Controller。
这些步骤是 B 内部的必要收拢，不扩展到全项目框架重构，也不改变 B→J 顺序。
上述统一组件设计已进入教程实施，当前状态以下面的最新核验为准。

internal.rest.support.HttpProblems 已由用户手写：create(status, title, detail)
创建独立问题正文，四参重载追加格式与前端约定一致的稳定 code；responseBuilder
使用 Spring 已有 ResponseEntity.of(ProblemDetail)，绑定状态和正文并统一
application/problem+json，允许调用方补受控响应头后 build。不统一认证方式或
缓存策略，不接受 Throwable，不自动生成日志或 errorId。参考完整源码位于
忽略的 target/tutorial-http-problems-reference，Java 21 独立编译通过。现有生产
文件已通过 mvn -pl linkssh-interfaces -am compile。助手新增 Bootstrap 测试目录中
镜像职责包下的 HttpProblemsTest，共 16 项，覆盖正文/HTTP 状态一致、扩展字段
隔离、受控响应头及缓存策略不被组件强加、非法码与 128 字符边界。合并现有
SshSessionHttpTest 30 项和 ArchitectureTest 15 项，共 61 项全部通过；测试初次
使用的旧版 HttpHeaders.containsKey 已在测试侧改为 getFirst 判空，未修改生产实现。

用户已完整替换 SshSessionController 和 SshHostKeyController，现有问题响应
全部调用 HttpProblems，不改变会话失败的 failure/sessionId 和配置缺失字段。
主机信任确认同时补 PostMapping、空身份 401，并移除覆盖本地 no-store 的缓存设置。
confirmationFailure 只保留确认用例特有文案、错误映射及 401 挑战头；调用者解析
暂保留现有单一实现，下一小步再收拢到 MVC 解析器，不复制到新的探测入口。
助手新增 SshHostKeyHttpTest 的 19 个 HTTP 场景，使用真实本地过滤器和 MVC
Controller、公开门面替身，验证后端 Principal 替换客户端身份、同一会话身份稳定、
确认参数传递、成功与失败 no-store、全部业务拒绝、无认证/会话关闭/非法来源拒绝、
非法路径和请求体、Controller 独立调用时无效身份拒绝、Profile 关闭及原始异常链传播。
结果不回显确认标识或异常链。合并 HttpProblemsTest 16 项、SshSessionHttpTest
30 项、ArchitectureTest 15 项共 80 项全部通过，公共问题响应的组件及当前调用点
收拢已验收。门面使用替身，不将该测试宣称为真实 SSH/SQLite 的端到端确认，
应用层确认过期、重放和快照规则沿用已有专项测试。

internal.rest.support.CallerSession 已由用户建立，不可变记录只持有已认证
会话 UUID 并校验非空，不持有令牌、不解析请求参数。后续专用 MVC 参数解析器
从已认证 Principal 创建它，完成 401 映射及注册后再替换 Controller 签名；解析器
交付前不得把此 record 直接作为 MVC 可绑定的入参。Java 21 下 Interfaces 及上游
compile 通过。确认 HTTP 夹具追加禁止查询参数伪造调用者的场景，并精确扫描
本轮规划的配置/Advice；现有代码四组合计 81 项通过，不视为解析器已经落地。

用户已完成 LocalCallerSessionArgumentResolver、LocalApiAuthenticationAdvice、
LocalCallerSessionWebConfiguration，并完整替换 SshHostKeyController。解析器仅接受
CallerSession 参数，只读 Principal，不绑定客户端 UUID；缺失或非法身份抛专用
嵌套 SessionRequiredException，Advice 仅映射该类型到固定 401/挑战头，继续复用
HttpProblems。配置仅在 local-windows 通过 WebMvcConfigurer 注册，不启用额外
EnableWebMvc，不假定远程用户名称也是 UUID。Controller 删除 Principal/Optional
解析及认证分支，只消费 CallerSession 并保留业务结果映射。
四份完整参考代码保存在忽略的 target/tutorial-caller-session-reference，Java 21
编译通过；隔离 MVC 参考装配验证无身份带伪造参数、非法身份、合法身份三条路径
通过。现已核验生产四文件，UUID 赋值误写 == 已由用户修正。Java 21 下运行
SshHostKeyHttpTest、SshSessionHttpTest、HttpProblemsTest、ArchitectureTest 共 81 项
通过，验证实际 MVC 注册、Advice、缺失/非法身份、查询参数伪造拒绝及真实过滤器
到 Controller 的身份传递。尚未涉及真实 SSH 网络和端到端登录，任务 B 仍未完成。

当前手写块完整替换 SshHostKeyController，新增 POST
/api/hosts/{hostId}/host-key/probe，无请求体；使用 CallerSession 和保存的 HostId
调用公开 probe 用例，服务端固定等待十秒。成功 200 返回现有 HostKeyChallengeResponse；
未知主机 404，地址变化或已有信任 409，探测/待确认容量不足 503。确认和探测复用
主机身份操作的固定错误文案及 HttpProblems，已有确认状态/错误码保持其语义。
探测不认证 SSH、不自动授予信任；中断恢复标记后传播，技术异常保留原始链。
本块只落地路由和正常/业务拒绝分支，超时、网络故障的安全问题响应及诊断关联
在下一块补齐，完成前不宣称探测 HTTP 入口已验收或任务 B 完成。完整参考代码
位于忽略的 target/tutorial-host-key-probe-reference，Java 21 编译通过，未修改生产
Controller，未运行拟新增路由的 HTTP 验证；待用户手写后再补专项。

当前用户提出固定 PROBE_TIMEOUT 及 confirmationFailure/hostKeyFailure 的维护
风险，方案补充见 ADR-0011。按 SSH 操作集中强类型超时配置，部署值由 Bootstrap
提供，定义及绑定位于 Interfaces 内部，避免反向依赖；各超时保留独立语义并在
启动时校验公开用例限制。问题响应增加不可变 HttpProblemSpec、按功能集中定义
及 HttpProblems.response(spec) 完整入口，消除 Controller 的重复模板包装，
保留显式业务结果映射和安全扩展字段。当前是设计细化，尚未创建这些组件或修改
现有超时。核验用户探测代码发现 probe 方法仍缺 PostMapping，且确认/探测分别
保留两个失败包装，未将当前探测路由标记为实现或验收完成。本轮仅同步方案，
业务实现继续按教程手写，不因设计讨论自动修改代码或扩大为全项目框架迁移。
用户同意方案并明确授权助手执行本小步，现已新增 HttpProblemSpec 并调整 HttpProblems，
将错误描述校验集中在 Spec（包内共用正文校验），原有正在使用的构造入口委托
统一校验，新增 create(spec)/response(spec)。随后按功能集中 SshHttpProblems
并一次替换本轮 Controller 包装，再接入强类型 SSH 超时配置；这些仍属于 B
内部收拢。问题定义包含状态、code、title/detail，构造时验证非空、4xx/5xx、
非空白文案及前端约定的错误码格式/长度。共享不可变定义，每次构造独立正文，
校验只有一个实现位置。助手新增七个组件场景，HttpProblemsTest 共 23 项；
合并确认 HTTP 20 项、会话 30 项及 ArchUnit 15 项，共 88 项通过。
随后 Java 21 的 mvn clean verify 全 Reactor 成功，报告共 572 项，其中 3 项
条件跳过，无失败或错误；Flatten POM 无未解析 revision，git diff --check 通过。
未修改用户的 Controller，未实现 SshHttpProblems 目录、调用点迁移或超时配置，
这些仍为后续教程步骤，不将新增统一入口等同于所有重复包装已经删除。

用户已落地 probe 路由，当前 PostMapping 存在。助手为实际主机身份 HTTP 适配
新增九个探测场景，验证八字段 Challenge、十秒预算、后端身份绑定及确认前不授信、
四类业务拒绝、未认证/查询参数伪造拒绝、技术异常原链传播和恢复线程中断；
Profile 关闭同时检查两个路由不可用。新增测试初次误将响应字段数计为九，已修正
为实际八字段并保留逐字段断言。SshHostKeyHttpTest 共 29 项，合并组件 23 项、
会话 30 项、ArchUnit 15 项，共 97 项通过；未连接真实 SSH，超时/网络故障的
受控诊断和安全响应映射仍未交付。

当前手写块新增 rest.ssh 包私有 SshHttpProblems，集中当前主机身份两接口实际
使用的六份不可变 HttpProblemSpec；完整替换 SshHostKeyController，分支直接调用
HttpProblems.response (spec)，删除 confirmationFailure 和 hostKeyFailure。
两操作共享相同 code 的同一份定义，固定文案按具体问题描述，状态及码值保持其
原语义，不缓存可变响应。参考文件位于忽略的 target/tutorial-ssh-http-problems，
Java 21 编译通过；生产文件待用户手写，当前 97 项不代表目录接入已验收。
下轮核验目录码值唯一及实际调用点，再进入 SSH 超时配置；未增加新的授权或框架模块。

用户提出使用枚举和统一 I18n 维护目录国际化。按 ADR-0011 补充方案，上一份
SshHttpProblems 常量类参考暂停套用，调整为按功能的 HTTP 问题枚举，枚举只存
状态/code，资源键由稳定 code 派生。新增通用定义契约，保留 HttpProblemSpec
作为当前语言的问题快照；统一 I18n 基于 Spring MessageSource，HttpProblems
通过依赖注入解析后生成响应，避免静态取 Bean、缓存已翻译响应或全局可变语言。
支持 zh-CN/en-US，默认 zh-CN；前端继续 ADR-0002 的 i18next/code 映射，后端
翻译负责 API 描述，不在 Controller 或枚举维护双语句子。实际依赖、资源绑定、
语言传递/兜底及测试随实现步骤一起处理。当前只更新设计，未修改业务代码，
97 项结果仍只覆盖现有代码，不代表枚举/I18n 已实现。

整体参考评估：用户指定同级 D:\Project\market-forge，已只读对照其 Maven 模块、
IResponseCode/CommonResponseCode/BusinessResponseCode、Response、GlobalExceptionHandler、
代表 Controller/Assembler、强类型配置及 ArchUnit。可参考统一契约、枚举目录、
响应工厂、集中协议异常映射、配置绑定和架构验证，按 LinkSSH 上下文边界适配。
保留 ADR-0001 的纵向模块，不整体改成 Market Forge 的横向 domain/application/
infrastructure/trigger 模块；不把其 types 职责整体搬入 shared-kernel。HTTP 保留
ProblemDetail 和已有状态/字符串 code，不直接替换成数值 code 的 Response<T>。
参考项目的 IResponseCode 有 i18nKey，但已查看的 Response.of 仍使用 getMsg，
异常处理器部分使用 exception.getMessage，尚未看到后端 MessageSource 语言解析
链路；只能作为错误契约结构参考，不能宣称已有完整 I18n 实现。LinkSSH 继续
使用受控翻译、异常链保留及安全诊断，配置/数据映射遵循本项目已有边界。
本次未改参考项目或当前业务源码，未运行参考项目构建；结论为源码设计对照，
不作为其功能、安全或运行表现的完整验收，也不把其服务端中间件引为桌面前置。

已按用户要求形成具体设计 docs/design/http-i18n-and-ssh-config.md，对应当时 Proposed
ADR-0012：明确公开最小 HTTP 定义/门面/本地枚举，解决 Bootstrap 前置过滤器
不能调用 Interfaces internal 的复用边界；内部统一 MessageSource I18n、语言
资源、响应装配和 SSH 配置。该公开门面方案尚待评审，不替代当前已接受的
过滤器固定安全输出，也不标记新类型或国际化已实现。详细设计列出迁移顺序与
完成标准，业务代码未修改，当前阶段仍为任务 B。

**当前实现（ADR-0012，经用户授权助手执行，取代上面的待实施状态）：**
已公开 HttpProblemDefinition、HttpProblems 与 LocalApiHttpProblems，内部按功能枚举
维护状态与稳定 code；Host 的 NOT_FOUND 只定义一次。I18n 基于 MessageSource，
统一处理 zh-CN/en-US、请求语言权重、语言族及缺键兜底，不缓存请求语言或可变正文。
Controller、Advice、Bootstrap 过滤器构造器注入同一门面，移除旧静态工厂、重复失败
包装与过滤器手拼 JSON；保留认证身份、Bearer 挑战、no-store 和 CORS，补充语言头。
GET/更新/删除缺失主机及缺失会话的 404 现在返回带 code 的问题正文，成功协议不变。
React 请求层按当前 i18next 语言统一发送 Accept-Language。

SshTimeoutProperties 集中 probe/connect/authentication/close 的默认 10s/10s/10s/5s，
支持部署覆盖并在启动校验；探测 30s 上限由 Execution 公开契约唯一维护。
探测 TIMEOUT/UNREACHABLE/UNEXPECTED 分别映射 504/502/500，转换前由显式诊断入口
生成 errorId，日志只保留异常类型和有界栈，不读取原始 message。诊断默认最多
20 帧/节点、3 层异常关系、2 条 suppressed/节点、8 KiB UTF-8；已知依赖失败 WARN，
未预期故障 ERROR。中断恢复标记后继续传播，未知异常不被全局转换为 400。
这只覆盖本轮探测转换边界，不等于接受或完成 Proposed ADR-0007 的全项目迁移。

验证：Java 21 下最小相关 Maven 专项 141 项通过，mvn clean verify 全量共 598 项，
595 项通过、3 项 Windows 下不适用的 POSIX 权限用例跳过，零失败，包含 Modulith
和 ArchUnit。前端 npm test 的 78 项及 npm run build 通过，保留既有大于 500 kB
包体提示。Interfaces JAR 包含基础、中、英文三份资源，Bootstrap JAR 已包含该制品；
10 份 Flatten POM 均无 ${revision} 残留，git diff --check 通过。
本轮 HTTP 测试使用业务门面替身，不连接真实服务器，不据此标记任务 B、1-6 或
第一章完成。下一教程块仅推进受控密码入口，复用既有
SshCredentialManagement；前端密码/信任交互、真实登录及终端仍按 B→C→D→E→F 推进。

密码请求载体已由用户新增 rest.ssh.request.ConfigurePasswordRequest，包含用户录入时
的公开 SshEndpoint 快照及短期 char[]，通过 AutoCloseable 表达清理责任，不使用
自动生成秘密访问器/文本表示的 Lombok Data 或普通密码 record。构造器复制输入，
调用方负责清理原数组及 copyPassword 返回的副本，close 幂等清理内部数组，关闭后
拒绝再次复制；密码不做 trim。该类型不是自动绑定 DTO，后续接入受限 JSON 解析时
统一处理解析/校验失败的清理，再接受保护 Controller 和协议测试。Java 21 下
mvn -pl linkssh-interfaces -am compile 已通过；尚未开放 HTTP 路由。

当前手写块为同包 ConfigurePasswordRequestReader：复用根 POM 继承的 Boot BOM
管理的 Jackson Core，子模块显式声明实际依赖。只接受平铺的 hostname/port/username/
password 四字段，正文最多 64 KiB，拒绝重复/未知/缺失字段、错误类型及额外 JSON 值。
密码通过字符缓冲区复制，读取缓冲区和临时密码数组在 finally 清理；解析器采用独立
受限配置及非复用缓冲池，不承诺第三方/JVM 副本清零。格式不符返回 Optional.empty，
不记录可能包含请求片段的解析异常；输入流 IOException 原样传播。合法结果仍需由
后续 HTTP 适配器负责关闭，身份校验及端点关联继续使用既有公开用例。
参考代码位于忽略的 target/tutorial-password-reader，已用本项目 Jackson 3.1.7 与
Java 21 编译并通过 15 个参考场景，包括非法输入、超限、Unicode、I/O 原因传播及
自有字节缓冲区清零。生产 Reader 和 POM 依赖尚待用户手写，参考检查不代表实际
HTTP 装配验证或任务 B 完成；下一块核验用户代码后接入专用转换器与受保护路由。

用户已新增生产 Reader 及 Jackson Core 依赖。核验发现 read 的缓冲区误写为
new byte[MAX_BODY_BYTES]，少了用于识别超限的一个字节，size > MAX_BODY_BYTES
无法成立。已新增生产类的两项边界回归：恰好 64 KiB 的合法 JSON 通过，合法 JSON
加空白达到 64 KiB + 1 字节的正文被错误接受，专项结果 2 项中 1 项失败。
这是代码缺陷复现，不是环境阻塞。当前停留解析器修正，用户需将缓冲区改为
new byte[MAX_BODY_BYTES + 1] 后重新验证；助手未修改生产代码，不推进 HTTP 转换器。

上述缓冲区遗漏已由用户修正，真实生产 Reader 的两项边界测试全部通过，解除该
小步阻塞。当前教程推进 ConfigurePasswordRequestHttpMessageConverter 与既有
SshWebConfiguration 的注册：转换器只读 ConfigurePasswordRequest 的 application/json，
复用 Reader，将预期无效输入交给现有 RequestProblemAdvice 返回 REQUEST.BODY_INVALID；
I/O 失败仍保留原因传播。通过 Spring 7 的 ServerBuilder 配置入口把专用转换器放在
通用 JSON 之前，保留默认转换器与现有 SshTimeoutProperties，不新增 EnableWebMvc。
成功解析的请求仍由后续 HTTP 适配器负责关闭，当前不开放密码保存路由。

完整手写参考位于忽略的 target/tutorial-password-converter；Java 21 编译与临时 MVC
夹具验证通过，覆盖类型/媒体选择、禁止本转换器写响应、默认 JSON 保留、两种语言的
统一错误、超限拒绝及 I/O 原因传播。夹具 Controller 不在生产目录，也未连接 SSH、
凭据存储或数据库。生产转换器和配置替换待用户手写后再做实际装配回归，不把参考
结果视为密码入口完成。下一块核验装配后再推进受保护 Controller 及请求生命周期。

当前方案调整（覆盖上文手写 Reader/专用转换器的推进安排）：用户质疑逐字段解析的
必要性后，收敛为标准 @RequestBody + 默认 Jackson 转换器。ConfigurePasswordRequest
保留既有目标快照、密码副本及关闭语义，仅增加显式四属性 JsonCreator 工厂；工厂
在成功或目标校验失败时清理已交付的临时密码数组。SshWebConfiguration 恢复只绑定
超时，移除 Reader、专用转换器及其旧边界测试，Jackson 直接依赖调整为 annotations，
版本继续由 Boot BOM 管理。生产替换由用户手写，助手本轮只维护文档及忽略目录参考。

该调整不代表默认 Jackson 已提供正文上限、重复字段拒绝或所有秘密清理保证：
请求大小/JSON 规则与请求完成清理需在框架边界统一落实，并验证绑定或校验失败、
Controller 未执行等路径。Jackson 在工厂调用之前产生或丢弃的中间数组不能承诺
应用可靠清零，不以此宣称端到端零副本。入口保护及 ADR-0009 红线保持，完成对应
回归前不开放密码路由。标准绑定参考在 target/tutorial-password-standard 编译及检查
通过，覆盖平铺字段、字符数组与空白保留、工厂交付数组清理和缺失字段拒绝；不将
该参考检查视为真实 HTTP、安全边界或所有错误路径已验收。

标准绑定替换已由用户完成：Reader、专用转换器及旧测试已移除，annotations 依赖和
属性工厂已接入，SshWebConfiguration 恢复超时绑定。新增 ConfigurePasswordRequestTest
8 项生产绑定/生命周期回归，合并 SSH HTTP、超时及 Modulith/ArchUnit 共 96 项通过。
请求类说明注释仍须改为标准 Jackson 创建，不再保留旧 Reader 的描述。

当前手写小步仅新增 rest.ssh.ConfigurePasswordRequestBodyAdvice：复用 Spring
RequestBodyAdvice，在正文成功交付后注册请求作用域销毁回调；后续参数拒绝导致
Controller 未执行或业务处理抛出异常时，仍关闭已交付的请求。无法注册回调时立即
关闭并保留原失败传播。仅支持同步密码录入，不捕获该请求到异步任务；不承诺
Jackson 尚未交付的中间副本清零。后续 Controller 可提前关闭，幂等回调作为兜底。
参考文件在忽略的 target/tutorial-password-lifecycle，Java 21 编译及四条临时 MVC/
注册失败路径通过；生产 Advice 留给用户手写后再核验实际装配。正文大小、JSON
策略及受保护密码路由仍待交付，任务 B 未完成，不因本回调开放密码入口。

请求结束清理 Advice 已由用户提交。新增真实 ConfigurePasswordRequestBodyAdviceTest
5 项，覆盖正常完成、后续参数导致 Controller 未执行、业务异常保留、提前关闭与
注册失败即清理；合并标准绑定和超时共 21 项全部通过。

当前手写块为密码正文 64 KiB 上限：在既有 Advice.beforeBodyRead 中用 JDK 有界
读取捕获实际正文长度，JSON 仍由默认 Jackson 解析，不恢复 Reader/专用转换器。
最多读上限加一个字节，不依赖 Content-Length，保留原请求头；自有缓冲区在失败时
立即清理，交付后注册独立的请求结束清理回调。超限使用 Spring ContentTooLargeException，
统一 RequestProblemAdvice 映射 HTTP 413 与 REQUEST.BODY_TOO_LARGE，配齐中英文资源。
不修改其他请求类型，不关闭容器拥有的原始输入流，不自动重试。

参考在忽略的 target/tutorial-password-size 编译与 MVC 检查通过，覆盖恰好上限、
超过一个字节、伪造小 Content-Length、中英文 413、原有格式错误、缓冲区清理和
I/O 原因传播。生产 guard/错误码/资源留给用户同步手写，尚未做其真实装配回归。
大小防护完成后继续框架 JSON 策略与受保护密码保存路由，不据此标记任务 B 完成。

大小防护生产代码已由用户完成，助手按明确授权补齐 BODY_TOO_LARGE 的两种语言
资源，并将 ConfigurePasswordRequestBodyAdviceTest 扩展为 13 项。覆盖恰好上限、
超限及伪造长度、无长度头、双语 413、错误正文脱敏、缓冲区清理、I/O 保留、请求
结束清理及其他 DTO 不受该限额影响。最小相关集共 123 项通过，随后 Java 21 下
mvn clean verify 共 619 项，616 项通过、3 项 Windows 不适用 POSIX 用例跳过，
无失败；包含 Modulith/ArchUnit。三份语言资源进入 JAR，10 份 Flatten POM 无
revision 残留，git diff --check 通过。未连接真实 SSH 或开放密码路由。

当前教程只修改 Bootstrap application.yml 的 spring.jackson：启用严格重复字段、
未知字段、额外 JSON 值拒绝，禁用标量自动强制转换与浮点转整数。该规则统一作用
于默认 Jackson REST 绑定，不恢复自定义 Reader、不增加依赖或业务模块；数字
字段须使用 JSON 数字，不能依赖字符串/浮点截断。现有统一请求错误映射负责安全
响应。助手已核对当前 Boot 4.1.2 的配置元数据，并在忽略的 target/tutorial-json-policy
使用实际 JacksonAutoConfiguration 验证一份合法输入和五种非法输入，均符合预期。
生产 YAML 留给用户手写，尚未执行新配置下的真实接口回归；核验后继续密码保存
Controller。默认绑定未交付的中间秘密副本清零保证不变，不宣称整个任务 B 完成。

严格 JSON 配置已由用户写入并附中文说明。新增 ConfigurePasswordJsonPolicyTest 六项，
从实际 application.yml 装配 Boot JsonMapper；真实 Host HTTP 新增五项严格输入
拒绝与数据库不变验证，并将旧的“额外字段拒绝或忽略”测试收紧为统一拒绝。
最小相关集 91 项通过，随后 mvn clean verify 共 630 项，627 项通过、3 项 Windows
不适用 POSIX 用例跳过，无失败，包含 Modulith/ArchUnit。当前仍未开放密码路由。

当前手写块为 SshCredentialController 与两个实际业务错误定义：
POST /api/hosts/{hostId}/credential/password，仅 local-windows 启用；CallerSession、
路径 UUID 先于 RequestBody 解析，调用既有 configurePassword，不复制保存/关联/补偿
编排。显式保存成功返回 204，无主机返回 HOST.NOT_FOUND/404，目标已变或已有另一份
凭据分别返回 EXECUTION.CREDENTIAL_ENDPOINT_CHANGED 与
EXECUTION.CREDENTIAL_ALREADY_CONFIGURED/409。不返回凭据 UUID，不覆盖已有凭据、
不授予信任、不认证 SSH、不提供秘密查询。Controller 关闭请求并在 finally 清理
传给应用用例的独立密码副本；技术异常按现有公开契约保留原因继续传播，不伪报
成功或自动重试，不扩展为 Proposed ADR-0007 的全项目迁移。

完整参考及临时语言资源在忽略的 target/tutorial-password-controller，编译和替身
协议检查通过，使用实际本地认证过滤器与调用者解析验证四类结果、认证前置、
no-store、临时数组清理和原异常原因保留；未调用真实凭据存储或 SSH。生产
Controller/枚举留给用户手写，两项新语言资源待枚举写入后由助手同步，以维持
资源与目录键集一致；随后再补实际源码的完整 HTTP 回归，不把参考视为任务 B 完成。

密码 Controller 与两个错误枚举已由用户写入，助手已同步中英文资源并新增实际
SshCredentialHttpTest 24 项。测试加载当前 application.yml 的 Boot MVC/Jackson 自动
配置，结合真实本地过滤器/调用者适配与公开应用门面替身，覆盖四类结果、双语、
来源/认证/参数顺序、严格 JSON、正文上限、no-store、数组清理及技术原因保留。
本轮最小相关集 82 项中 81 项通过、1 项 JSON null 分支错误；语言键集及架构检查通过。

该错误属于前述 Advice 参考代码遗漏：JSON null 会在 afterBodyRead 中变成空对象，
当前绑定关闭回调与 catch 中关闭对象都会触发 NPE，无法正常返回 400。
修正方式是在 afterBodyRead 最前面遇 body == null 时直接 return null，让 Spring
依据 RequestBody 默认 required=true 统一拒绝；正文原始缓冲区仍由独立回调清理。
忽略目录 target/tutorial-password-null 的修正参考已验证该 HTTP 回归返回 400 且不
调用凭据用例；助手未修改生产 Advice，待用户手写修正后重跑。不推进任务 C，
不将该参考通过或此前全量 630 项结果表述为当前密码入口已全部验收。

JSON null 分支已由用户修正。实际 SshCredentialHttpTest 24 项全部通过，合并相关
组件、严格 JSON 与 Modulith/ArchUnit 共 82 项通过；随后 mvn clean verify 共 654 项，
651 项通过、3 项 Windows 不适用 POSIX 用例跳过，无失败。10 份 Flatten POM 无
revision 残留。任务 B 完成协议层验收；新密码 HTTP 测试使用公开应用门面替身，
未通过该测试连接真实服务器，真实凭据/服务器/UI 联合闭环仍按 E 验收。

当前进入任务 C，首个手写块只新增 linkssh-desktop/src/features/host/host-key.api.ts：复用
requestJson/requestVoid 和 HostResponse 目标字段，提供探测与明确确认两个 API，
确认请求仅发送当前探测记录的 confirmationId，并从同一结果取得 hostId。
不硬编码服务地址，不自行取认证或解析错误，不持久化/记录确认标识，不自动重试
确认。类型中的到期时间为 ISO 字符串，最终有效性由后端校验。本块不提供密码
提交，不新增页面文案或 UI 自动探测；后续先做首次指纹确认交互，再接密码录入。
完整参考在忽略的 target/tutorial-host-key-api，通过现有 TypeScript 配置的类型检查；
生产文件留给用户手写，前端真实构建/API 回归及页面交互尚未完成。

首次信任 API 已由用户写入，npm run build 通过。助手新增 host-key-api.test.mjs，
Node 报告 6 项通过，覆盖探测无凭据、确认正文只含记录标识、204、稳定错误码及
诊断不回显、网络失败不重放、取消传播。未修改实际后端地址或打包配置，未发起
真实网络探测。保留既有大于 500 kB 的包体提示。

当前只手写 HostKeyConfirmationDialog.tsx：沿用原生 dialog 与主题 token，展示
探测目标、算法、SHA-256 指纹和本地化到期时间。组件接收 challenge、pending、
disabled、errorMessage 与 onConfirm/onClose；父层负责异步提交与去重，组件不自动
探测或确认。pending 同时禁止确认及关闭；disabled 只禁止确认，仍允许关闭。
关闭时由父层卸载，新探测结果以后用 confirmationId 作为 React key 重新挂载，
不把该标识写入 DOM、日志或持久化。有效期仅展示，最终有效性仍由后端判断。
助手已补齐 hostKey 中英文资源；忽略目录 target/tutorial-host-key-dialog 的完整
参考通过实际语言类型检查和双语 SSR 的 10 次渲染验证，包括禁用组合、内部标识
不展示、无效日期兜底及无自动回调。SSR 不代表原生弹窗焦点或 Escape 的浏览器
交互已验收。生产组件仍由用户手写，下一步再挂载到主机操作流程，任务 C 未完成。

确认弹窗已由用户写入。助手新增 host-key-dialog.test.mjs，双语/禁用组合及异常日期
等 10 个子场景通过，与 API 合计 Node 报告 17 项，npm run build 通过，保留已有
包体提示。SSR 只验证输出契约，不宣称真实浏览器 showModal、焦点或 Escape 已验收。

当前手写完整块新增 HostKeyTrustAction，并在 HostSidebar 的选中主机下方挂载。
操作身份用 ref 同步去重，探测用 AbortController 支持取消并忽略迟到结果；确认
只提交当前展示的快照，保存期间不关闭，失败后禁止重放该确认，需关闭并重新检查。
成功/已有信任仅刷新配置列表，不修改在线状态，不建立 SSH 会话。组件卸载时取消
探测，不把已发出的确认写入解释为可回滚；侧栏按主机/地址/用户名 key 隔离目标，
编辑时不同时提供身份操作，切换目标丢弃旧快照。确认标识仅在组件内存，不入 Store。
助手已补齐状态/安全失败的中英文文案。忽略目录 target/tutorial-host-key-action 的
组件及侧栏参考类型检查通过，六类模拟覆盖重复点击、旧结果、确认失败、卸载、
已有信任及会话失效；不是实际 React DOM 或真实 SSH 验收。生产操作组件与侧栏
接入留给用户手写，之后核验实际页面，再继续密码录入，任务 C 未完成。

HostKeyTrustAction 及侧栏挂载已由用户完成，实际 npm run build 与 API/弹窗共
17 项测试通过，保留既有大于 500 kB 包体提示。忽略目录的六类操作模拟已改为加载
生产组件源码并通过，覆盖重复点击、取消后的旧结果、确认失败不重放、卸载、
已有信任及会话失效；该模拟替代了 hooks，不是实际 React DOM/浏览器验收。
侧栏按主机/地址/用户名 key 隔离目标，编辑期间隐藏该操作，确认成功仅刷新列表。

当前手写块只新增 features/host/credential.api.ts，提供 configureHostPassword。
CredentialTarget 复用公开 HostResponse 的目标四字段，正文显式白名单为 hostname、
port、username、password，不展开整个主机对象，不提交 displayName、信任布尔值或
内部凭据引用。使用共享 requestVoid/Endpoint/认证/语言头，保存接受空 204，密码
保留原有空白，不自动重试。调用方后续必须显式提示保存、读取完整主机详情快照、
清空录入控件并释放引用，不把 JS 字符串清零作为保证；不将本 API 当作已登录。
忽略的 target/tutorial-credential-api 参考已通过类型检查和请求构造/失败传播检查，
生产文件留给用户手写，真实前端请求回归、密码弹窗及页面联合交互仍待下一块。

密码保存 API 已由用户写入，新增 credential-api.test.mjs 的四个子场景，Node
报告 5 项通过，与信任 API/弹窗合计 22 项及 npm run build 通过，保留既有包体
提示。覆盖四字段白名单、目标编码、空白/空密码保留、204、安全错误及失败不重试；
HTTP 使用合成数据和 fetch 替身，不访问真实凭据或 SSH。

当前仅手写 HostPasswordDialog.tsx，复用原生 dialog 与主题样式，显示录入时的
目标快照，明确操作会保存密码、不会登录或覆盖已有凭据。密码只放在非受控
password 输入和提交所需局部变量，不入 React 状态/全局 Store。提交先清空控件再
调用回调，关闭、卸载及 disabled 时清空；pending 阻止提交/关闭，disabled 仍允许
关闭。保留后端已有空密码语义，不擅自 trim 或补占位值。父层下一块负责加载完整
主机详情、同步防重入与异步保存，不把 onSubmit 返回解释为服务端保存完成。
助手已补齐 credential 中英文资源。忽略目录 target/tutorial-password-dialog 参考
通过类型检查、8 种双语 SSR 状态和 6 类清理/提交模拟；模拟不证明实际浏览器的
密码管理器、原生 dialog 或所有字符串副本清理。生产组件留给用户手写，随后再
接保存编排与侧栏入口，任务 C 仍未完成。

密码弹窗已由用户写入。新增 password-dialog.test.mjs 的 10 个双语子场景，Node
报告 11 项，与既有 API/信任弹窗合计 33 项及 npm run build 通过。已有六类清理/
提交模拟改为加载当前生产源码并通过，不代表真实 React DOM、密码管理器或物理
字符串清零验收。保留既有包体提示，未改依赖及桌面交付配置。

当前完整手写块新增 HostPasswordConfigurationDialog，并由 HostSidebar 提供入口。
打开后先加载完整详情，已有凭据时只提示不可覆盖；目标来自本次详情快照，密码
不入状态。用 ref 同步限制当前弹窗只提交一次，保存中禁止关闭，失败后保留稳定
码且禁用再次提交，要求关闭并重新核对。成功才通知父层关闭并刷新列表，刷新不
重放写入或变更在线状态。配置读取可取消；卸载不解释为已撤销服务端密码写入。
侧栏密码流程与原有配置编辑/信任操作互斥，密码弹窗打开时卸载当前探测操作。
已有双语资源可复用，无需新依赖或新业务模块。参考在忽略的
target/tutorial-password-config，组件及侧栏类型检查与异步模拟通过；生产替换
留给用户手写，之后补实际 API/UI 回归和浏览器交互，再按任务 D/E 接真实连接。

密码配置编排和侧栏入口已由用户完成，实际 npm run build、相关 API/弹窗 33 项
测试通过；既有异步模拟改为加载实际配置组件源码并通过，覆盖快照加载、同步
去重、保存中禁止关闭、失败后禁止再次保存、已有凭据、取消、会话失效及目标
错配。不冒充真实 React DOM 或服务器验收。未改业务生产文件、依赖或打包链路。

当前开始准备任务 D 的最薄会话 API，C/D 的原生弹窗切换、焦点及真实页面联合
交互仍单独保留验收，不将 C 或第一章整体标记为完整通过。手写文件为
features/execution/ssh-session.api.ts：连接仅提交 hostId，后端生成运行 sessionId；
查询和断开以 sessionId 为路径，不混用主机 ID。复用共享请求层，GET 支持取消，
连接和断开不提供将取消等待等同撤销写入的入口，不自动重试或重连。
状态类型与现有后端五种生命周期一致，响应只声明运行标识/状态，不持有密码。
忽略目录 target/tutorial-ssh-session-api 的参考已通过 TypeScript 检查和请求契约
检查，生产文件留给用户手写；下一块再核验 API 并接会话状态与操作 UI。

会话 API 已由用户写入，最终位置为 features/execution/ssh-session.api.ts。助手新增
ssh-session-api.test.mjs，随用户移动文件同步测试导入路径；6 项 API 回归及构建通过，
此前与密码/信任回归合计 39 项通过。覆盖 hostId 连接、sessionId 查询/断开、空
204、稳定错误码、查询取消与连接/断开失败不重试。未发起真实 SSH 或修改业务源码。

当前只手写 features/execution/ssh-session.store.ts：以主机 ID 索引已知运行会话，
会话标识/状态与 statusVerified 表达“最后已知状态是否仍已核对”，不把未知状态伪报
断开，也不丢失查询/断开所需的 sessionId。连接成功登记与同会话查询更新分开，
更新、标未知和移除均核对当前 sessionId，旧结果不能影响替换后的新记录。
只复制协议字段，不依赖 Host Store、不用 persist、不保存密码、错误正文或网络
客户端。该 Store 只记录观察结果，不发请求；连接防重入、异步操作、未知连接结果
及 UI 状态仍由下一块编排，不能把 registerSession 当作发起连接的方法。
忽略目录 target/tutorial-ssh-session-store 的参考通过类型检查及真实 Zustand 的
快照隔离、未知保留、恢复确认、旧结果隔离、分主机移除检查。生产 Store 留给用户
手写，之后补实际 Store 回归，再接连接/断开按钮和共同在线状态，任务 D 尚未完成。

会话记录 Store 已由用户写入。新增 ssh-session-store.test.mjs 的五个子场景，Node
报告 6 项，与会话 API 合计 12 项及 npm run build 通过；验证协议快照复制、待核对
保留标识、正确查询恢复、旧会话结果隔离、分主机移除及缺失记录不创建假会话。
用户本轮其他既有资源修改保持原样，助手未改业务生产代码。

当前手写块新增 execution/ssh-session.operations.ts：操作 Store 只保存各主机的
操作阶段、pending、安全错误码及结果是否未知，复用既有运行会话记录，不重复
存会话或密码。共享 run 编排同步防重入、会话可用性检查、失败收敛和完成状态，
避免连接/查询/断开各复制一套流程；结果登记在全局 Store，不因组件卸载丢失。
查询 404 仅在 code=EXECUTION.SESSION_NOT_FOUND 时移除，连接/查询响应的标识及
状态与当前契约不符时不伪报成功。断开或查询失败保留已知 sessionId 并标记待核对，
可显式查询恢复；不自动重试、重连或轮询。

连接结果未知且没有取得 sessionId 时阻止再次连接；当前后端不提供按主机恢复
未知会话的公开查询，必须保留这项限制，不能宣称普通刷新可找回。明确协议拒绝
只表示本次未连接/认证失败，不触发自动重试；后续 UI 在用户修正配置后才允许
显式重试。远程恢复或幂等连接需真实需求驱动单独评估，不附带扩展本轮服务端。
忽略的 target/tutorial-ssh-operations 参考通过类型检查和真实 Zustand/替身 API
检查，覆盖同步去重、未知连接阻止重放、明确拒绝后的显式再请求、失败标识保留、
刷新恢复、404 语义、会话失效、响应错配及旧结果隔离。生产操作 Store 留给用户
手写后再补正式回归，随后接按钮及统一在线状态，C/D 页面联合验收仍未完成。

操作编排已由用户写入，新增 ssh-session-operations.test.mjs 的 10 个子场景，
与 API、Store 共 23 项通过。主机列表测试同步移除对假 offline 字段的依赖，新增
配置刷新不覆盖或清理 Execution 已知会话的回归；四份测试合计 28 项及构建通过。
本轮未改生产业务/适配代码，保留用户暂存与其他已有修改。

下一手写块为统一状态投影 ssh-connection-state、共用 SshConnectionStatus 和
SshSessionControls，同时接入侧栏、顶部栏、终端，删除 HostItem、配置映射及
演示主机的假在线字段。状态从会话快照、操作阶段和本地认证可用性派生，不另存
一份在线标志。查询或断开失败、认证失效及未知连接不能继续显示绿色已连接。
组件只显式调用操作 Store，不自动发请求、重连或绕过共用 Endpoint/认证层。
忽略目录 target/tutorial-ssh-controls 的三份新文件及七份现有文件覆盖参考通过
整合类型检查、10 个状态投影检查及双语静态渲染的 14 个场景；状态 Hook 为替身，
不等价于浏览器或真实 SSH 验收。中英文 sshSession 资源已由助手直接补齐，
生产视图与模型待用户手写，后续再补实际装配回归。第一章、任务 D/E 均未完成。

用户已写入状态投影、共用状态组件、操作组件及部分调用点，随后明确授权助手执行
本步剩余替换。助手补齐侧栏组件导入、Header 解构参数、AppShell 主机身份传递、
TerminalPanel 共用状态及未接通终端提示；删除 HostItem、配置映射和演示主机中的
假在线字段。保留用户已写内容及格式，不扩大为后续业务开发授权。

新增 ssh-session-ui.test.mjs，使用实际生产组件、状态 Hook、Store 和 AppShell
验证双语按钮禁用、查询/断开失败后的核对入口、未知连接禁止重放、未知错误码
兜底、本地认证失效、加载禁用及四处状态一致；不展示运行标识或原始诊断内容。
SSR 测试内显式同步 Zustand 初始快照，不使用替身状态 Hook；26 项通过，但不
代表已验证浏览器订阅更新、真实点击、原生 dialog 或真实 SSH。其余八份受影响
回归共 61 项通过，合计 87 项；npm run build 通过，仅保留既有大资源块提示。
双交付打包配置、Java、Rust 均未调整。下一步仍为任务 D 的主机删除交互及 C/D
真实浏览器联合验收，再按 E 做真实服务器完整闭环，第一章尚未完成。

本轮按任务 D 推进主机删除交互教程，复用既有 deleteHost 和 DELETE /api/hosts/{id}，
不增加服务端删除、凭据清理或会话关闭用例。删除仅移除配置，已保存凭据保留。
固定弹窗目标快照，展示名称、地址、用户名，默认焦点放关闭按钮；当前客户端有
已知会话（含待核对）、正在执行会话操作或未知连接结果时阻止删除，并在确认时
重新检查。此为客户端交互防护，不宣称服务端全局互斥或跨客户端原子保证。

请求提交后同步防重入，期间不能关闭；不因卸载取消写操作或向已卸载视图回调。
204 或明确的 404/HOST.NOT_FOUND 视为目标配置已不存在，关闭并刷新列表；其他
失败不回显原始异常、不在当前弹窗重放，关闭后先刷新核对。刷新复用配置 Store
的选择恢复及错误提示，不修改运行会话或删除凭据。
忽略目录 target/tutorial-host-delete 提供完整弹窗和侧栏参考，整合类型检查、26 个
双语参考场景通过；Hook、API、原生 dialog 为替身，不等于生产装配或浏览器验证。
中英文 hostDelete 资源由助手直接补齐，npm run build 通过，保留既有大资源块提示。
生产弹窗和侧栏接入待用户手写，之后补实际回归，再完成 C/D 浏览器与 E 真实服务器
联合验收。两处已有 AD 文件保持原样，第一章仍未完成。

删除弹窗及侧栏已由用户写入。实际 npm run build 在 TypeScript 阶段失败：
HostSidebar.tsx 第 24 行使用 HostItem，但缺少 import type {HostItem} from
"./host.types"。按教程约定停在本步指导补齐导入，不提前标记删除交互通过或进入
真实服务器验收。本轮未改生产代码，待补齐后再跑构建及删除实际回归。

用户已补齐 HostItem 导入，npm run build 通过。新增 host-deletion.test.mjs，
使用生产弹窗源文件、真实 API/请求层和 Store，覆盖双语目标展示、凭据保留说明、
侧栏入口、已知/待核对会话阻止删除、进行中/未知连接阻止删除、本地认证失效、
同步去重、提交中阻止关闭、准确 404 语义、网络失败不回显/不重放、提交前状态
复查、保留其他主机会话以及卸载后不回调。回调测试仅替换 React Hook、翻译
读取和原生 dialog；实际弹窗与侧栏另由 React SSR 检查装配。测试驱动器初次
存在变量遮蔽错误，已在测试侧修正，未改生产实现。
删除、主机 API、主机 Store、会话 UI 和操作编排五份测试合计 75 项通过；构建
通过，仅有既有大资源块提示。生产代码保留用户原样，已有 AD 文件未动。
下一小块为用户在当前源码开发窗口创建无凭据的临时配置，先取消删除并刷新
确认仍存在，再确认删除并刷新确认消失；记录原生 dialog 行为、列表选择及语言。
真实页面及服务器验收仍未完成，不把 SSR 或替身生命周期当作浏览器验证。

本轮读取 Git 状态确认上述改动已提交，两处既有 AD 文件保留。删除的真实页面
结果尚未由用户确认，继续保持待验收。为后续 C/D/E 联调准备最新一体开发窗口：
复用 prepare:bundled 更新 Java/JAR/Runtime 输入，使用 tauri dev 显式合并
tauri.bundled.conf.json，由其启用 bundled-backend 和受控本地启动链路，不裸跑
默认纯客户端，也不手动 java -jar 绕过启动协议。原生负责发现环回随机端口和认证，
前端继续使用共享请求层。CLI 参数已通过本地 dev --help 核对，资源路径存在；
本轮未执行打包、启动应用或接触真实凭据，不能据此标记联合验收通过。
当前手动块仅启动最新一体开发窗口，保存一条本人有权访问的测试主机配置并刷新
确认仍存在；保存不代表登录，预期显示无已知会话。密码只在后续本地录入控件
输入，首次信任必须通过可信渠道核对，随后才测试真实登录、查询和断开。

用户确认“保存真实测试主机，验证基本没问题”。据此记录测试主机保存及基础
操作通过用户验收，不扩展认定密码录入、首次信任、真实登录、删除页面或第一章
已验收。后续先在本地录入密码并确认保存，再通过可信渠道核对服务器身份，
最后建立 SSH 会话、查询及断开；实际秘密不进入聊天或日志。

按用户要求，将仓库根目录 33 个历史验证日志移入已被 Git 忽略的 logs/，合计
1,860,174 字节；移动前后 SHA-256 一致，根目录剩余 .log 为零，未覆盖或删除文件。
本地 AGENTS.md 更新为开发验证输出统一进入 logs/verification/<随机标识>/，
读取诊断后按任务清理临时目录；本次归档的历史日志保留，不递归清空 logs/，
不改变业务运行或审计日志策略。本轮仅文档、局部协作约束和日志归档，无业务
代码变更，不重复运行构建；两处已有 AD 文件及其他已有修改保持原样。

用户随后提交“完成链接”反馈及实际桌面截图。记录真实 SSH 连接成功的用户验收：
侧栏行、会话操作区、顶部栏及终端均显示已连接，连接按钮禁用，查询状态和断开
按钮可用；终端清楚提示输入输出尚未接通。此为真实页面反馈，不是本轮重新执行
自动测试或独立检查服务器端进程的结果。不据此推定查询、断开、重启复用凭据、
负向场景或删除页面已经通过，第一章仍未完成。
下一块依次手动查询仍在线、断开后显示无已知会话，再正常关闭并重新打开同一
应用/同一数据目录；配置应保留而运行会话不自动恢复。直接点击连接验证复用
凭据和信任，无需重新录入或确认。完成后再按计划收尾余项，推进 1-7 PTY。
本轮同时记录交互改进待办：CONFIGURATION_REQUIRED 目前使用通用提示，配置
完成后旧失败提示未自动失效。后续需按安全公共字段区分缺少凭据/信任，并在
配置状态改变时核对提示；当前反馈只记录问题，不附带改动业务代码或扩大验收。

用户明确反馈“重启后，正常连接”。记录 E 的应用重启后再连接正常路径通过用户
验收，配置及本地连接准备材料在实际正常流程中可继续使用。反馈未单独描述是否
重新录入凭据或确认信任，不额外宣称所有材料恢复细节均已独立检查；也不将此
扩展为显式查询/断开、删除页面、错误密码、拒绝信任或目标变更验收通过。
本轮仅同步进度文档，未改业务代码、未新增测试或重复构建；差异空白检查通过。
继续按现有 D/E 完成剩余验收，后续 1-7 目标仍为真正的 Shell/PTY 和终端输入输出，
不增加章节或提前进入 AI，也不将真实连接成功等同于第一章全部完成。

在助手明确要求验证“查询状态仍在线、断开后无已知会话且连接按钮恢复”的上下文中，
用户回复“都正常”。据此记录真实状态查询及显式断开通过用户验收，连同此前真实
连接和重启再连接，正常会话生命周期已通过。后续不再反复要求相同正常路径验证。
保留现有规划中尚未确认的删除页面、错误密码、拒绝信任及目标变更场景；下一块
只用无凭据临时主机配置验收取消删除保留、确认删除消失及刷新，不动已连接的
真实测试主机。完成余项后按既定顺序进入 1-7 Shell/PTY，不新增扩展步骤。
本轮仅同步进度文档，未修改业务代码或新增验证日志，文档差异检查通过。

在助手要求用无凭据临时主机检查“取消删除后刷新仍存在、确认删除后刷新消失”的
上下文中，用户回复“正常”。据此记录两条删除页面主流程通过用户验收，D 的
连接/查询/断开/删除正常交互完成；不重复要求这些已确认操作，也不触碰真实
测试主机或已保存凭据。此前 75 项自动回归不在本轮重复运行。
1-6 继续收尾已有 E 负向清单：错误密码、拒绝信任、目标变更；不能把删除反馈
扩展为这些场景已经通过。下一小块用同一服务器的新临时配置验证取消服务器
身份确认不保存信任，再次探测仍要求确认；无需录入密码或改变服务器公钥，
不改动已信任的真实主机配置。本轮仅同步文档，未修改业务实现，空白检查通过。

用户确认取消身份确认后再次探测仍要求确认，拒绝信任主流程通过。随后用户明确
授权助手直接核验剩余项。新增四组真实 HTTP + 临时 SQLite 场景，验证地址/端口
更新使旧信任失效，名称/用户名更新保留信任，凭据关联保留，旧目标快照确认被拒绝。
前端操作编排增加认证失败/密钥不符/凭据不可用不登记会话及不自动重试回归，
双语真实组件 SSR 增加对应文案、按钮和跨视图状态检查。未改生产代码。
后端专项 184 项通过，包括回环 MINA SSH 服务器的错误密码及指纹不符拒绝；
前端五份相关回归 88 项、npm run build 通过，仅有既有大资源块提示。上轮中断
的全量构建未完成，本轮重新执行 mvn -B clean verify 成功：658 项，655 通过、
3 项平台条件跳过，无失败或错误；含 ArchUnit 15 项和 Modulith 2 项。消费 POM
无残留 revision 占位符。Java 21 仅对命令进程指定，未修改全局环境。
结合用户真实页面正常路径、取消信任及本轮分层自动化证据，1-6 按当前功能范围
验收完成，进入 1-7 的下一步准备，不宣称第一章整体或终端命令交互已经完成。
验收范围详见 docs/development/ssh-connection-acceptance.md；未对用户真实服务器
发起错误密码尝试、修改真实主机/系统密钥链或执行远程命令。SSR 不等价于桌面
负向场景逐项点击，保留这项验证局限。配置完成后旧错误提示及缺失条件细分属于
已记录的界面改进待办，本轮不扩展实施或无限阻塞 1-7。

本轮读取原教程第 1-7 节，确认目标为打开终端、原始按键输入、输出读取、尺寸
调整和断连处理。LinkSSH 沿用 MINA；通信方式在 G 开始时比较并记录 ADR，不
直接照搬教程的 HTTP 轮询，也不在当前值类型步骤决定协议。
当前手写块仅新增 execution 根包的 SshTerminalId 和 SshTerminalSize。终端
标识与 SSH 会话标识分离，不能代替调用者归属校验；尺寸是字符列/行，范围
1..1000，属于当前产品输入约束而非协议上限或缓冲预算，打开与 resize 共用。
后续门面、出站端口、MINA 通道资源所有权、有界 I/O、授权、通信及 xterm.js
依次推进，当前不开放任意命令路由或 Agent 执行能力。
两份完整参考位于忽略目录 target/tutorial-ssh-terminal-contracts，指定 JDK 21
javac --release 21 -encoding UTF-8 -Xlint:all 编译通过；生产代码待用户手写，
不据此认定 PTY 已完成。本轮无新模块/依赖或生产实现，未生成验证日志。

SshTerminalId 与 SshTerminalSize 已由用户写入，指定 JDK 21 的
mvn -B -pl linkssh-execution -am compile 通过，无依赖变更。下一手写块为根包
SshTerminalManagement，先收拢 open/resize/close 和同用例的命令/结果，不机械
创建三个接口。终端 ID 后端生成；同一父连接首期最多一个活动或正在打开的终端，
重复打开明确拒绝，不自动关闭旧通道。关闭终端保留父 SSH 连接，关闭并不保证
撤销远端已执行操作；断开父连接后子通道必须释放，资源并发在后续实现验收。
所有操作显式接收可信调用者会话身份，打开须校验父连接归属，后续操作校验
终端归属。当前旧 SSH 连接注册表尚不表达调用者绑定，后续实现必须先补齐可信
绑定/授权再开放终端入口，不能只用 findStatus (CONNECTED) 或 UUID 代替授权。
普通不可访问/重复打开/容量拒绝使用类型结果；技术异常保留诊断原因，中断传播
并完成资源清理，HTTP 不序列化异常链。当前仅契约，不创建 Controller 或开放
远程终端能力。输入输出的字节所有权、读取语义、缓冲预算和背压下一块独立明确，
不提前用 StringBuilder、破坏性 read 或通用 CRUD 拼装双向通道。
忽略目录 target/tutorial-ssh-terminal-lifecycle 中完整门面参考通过 Java 21
javac --release 21 -encoding UTF-8 -Xlint:all 编译，复用实际已编译值类型。
生产门面留给用户手写，不据此认定身份绑定、Shell/PTY 或资源释放已经实现；
本轮仅文档及忽略的参考，未生成验证日志，已有用户修改和暂存状态保持原样。

用户已写入 SshTerminalManagement，指定 JDK 21 的
mvn -B -pl linkssh-execution -am compile 通过。下一个手写块只新增公开
SshTerminalData，作为输入/输出共用的原始字节载体，保留控制序列及跨块编码，
不提前转成 String。单块最多 16 KiB，工厂校验后仅复制有效 offset/length 区间，
不保留读取缓冲未使用尾部。copyTo 使用调用方缓冲区，检查完整边界后才写入，
不暴露内部数组。使用方必须关闭块并清理源/目标缓冲，toString 固定脱敏。
size/copyTo/close 同步避免复制与关闭竞争，重复关闭幂等；不声称能清除 JIT、
SDK、序列化或 WebView 的其他副本，也不把终端正文写入日志/Prompt/审计正文。
单块大小不是队列容量或流量限制，后续单独定义背压、消费确认及结束状态，
当前不添加破坏性 read、无限缓存、输入重试或自动执行整行命令 API。
忽略目录 target/tutorial-ssh-terminal-data 的完整参考经 Java 21 编译及边界/
生命周期检查通过，包含有效区间复制、源修改隔离、完整目标校验无部分写入、
长度及偏移非法/溢出、关闭后拒绝读取、实际内部数组清零及最大块边界。
生产载体仍待用户手写；当前公开门面没有输入输出方法，本轮不据此标记其完成。
未改生产文件、未新增依赖或验证日志，用户已有修改/暂存和两处 AD 文件保留。

用户已写入 SshTerminalData，新增四项实际 JUnit 回归，验证有效区间复制及源/
目标隔离、目标不足时无部分写入、关闭实际清零并释放引用且拒绝继续读取、
空块/超限/负偏移/偏移溢出及最大块边界。指定 JDK 21 执行
mvn -B -pl linkssh-execution -am -Dtest=SshTerminalDataTest
-Dsurefire.failIfNoSpecifiedTests=false test 成功，四项无失败/错误/跳过。
下一手写块仅在现有门面增加 write 和嵌套 WriteResult，复用原始字节载体，
同一终端串行写入、不得追加换行或解释控制序列。调用期间借用数据块，调用方
保持打开并最终关闭；实现清理自身临时副本，不长期持有输入正文或记录日志。
WRITTEN 仅表示整块交给底层通道，不表示远端完成；不可访问和 INPUT_BUSY
必须保证本块完全未写入。部分写入或开始提交后超时/中断/故障而结果不确定时
停止该终端输入并回收通道，不自动重放，不据此关闭父 SSH 连接。
这是输入语义而非传输协议决策；输出消费确认、有界缓存和通道实现下一块继续。
参考完整门面位于忽略目录 target/tutorial-ssh-terminal-write，复用实际生产类型
经 Java 21 编译通过；生产 write 契约待用户手写，当前无输入或命令执行入口。
本轮仅测试、文档及忽略参考，未修改生产实现、未创建验证日志，既有修改保留。

用户已写入 write 和 WriteResult，指定 JDK 21 执行
mvn -B -pl linkssh-execution -am compile 成功。下一块在同一门面新增 read、
ReadResult、Output 和 ReadState，不另建读取服务。输出按字节位置 [offset,
nextOffset) 表达，起始 0，消费方实际处理上一块后才用 nextOffset 请求；请求
位置同时确认此前数据已消费。后端在确认前保留有界可重读内容，不返回即删除；
先校验身份和位置，不接受超出此前交付范围的确认，也不默默回退或跳过缺口。
首期单顺序消费方，并发 read 返回 READ_BUSY 且不推进位置。IDLE 表示等待期无
新输出，正常 END_OF_STREAM 必须在输出尾部消费完之后返回，不代表零退出码。
技术故障保留诊断原因，不伪装成 EOF；不可访问及位置不可用分别表达，不能
用空数组代替所有状态。Output 构造成功转交 SshTerminalData 所有权，close
只清理返回副本，不确认服务端消费。字节区间差必须等于 data.size，避免长整型
回绕或错误位移；toString 固定脱敏。该契约不决定 HTTP/WebSocket，具体有界
缓存、背压/超时及传输写入确认仍待实现验收，不能由本步代码推定可靠交付完成。
忽略目录 target/tutorial-ssh-terminal-read 的完整门面参考经 Java 21 编译、
输出范围/极值/失败不接管数据/关闭清理检查通过；无真实读取实现或新依赖。
生产 read 契约待用户手写，本轮仅文档与忽略参考，不修改生产代码或生成日志。

用户已写入 read、ReadResult、Output 和 ReadState，指定 JDK 21 执行
mvn -B -pl linkssh-execution -am compile 通过。下一手写块为内部出站端口
SshTerminalPort：open 复用已认证的父连接并返回 Optional<Channel>，空结果仅
表达父连接不可用，不吞技术故障。Channel 收拢 write/read/resize/close，复用
公开门面的数据与结果类型，不复制 DTO、不扩张为新模块或公开 SDK 访问接口。
应用层先完成父连接归属校验、预留单终端及额度，再打开通道；返回成功后接管
句柄，注册失败须关闭。终端 ID、调用者和句柄的关联由应用层注册表负责，句柄
不出模块。返回前失败由适配器回收候选资源，父连接断开/替换与打开必须协调，
不能只依赖之前的 CONNECTED 检查。父关闭终止子通道/任务，主动终端关闭清理
缓存但保留父连接，正常 EOF 的尾部按 read 消费，所有缓存仍须有界。
本步只定义边界，后续才实现注册表、身份绑定、缓存/背压及 MINA 通道，不声称
这些安全和并发约束已由接口自动保证。没有引入新依赖、协议或模块。
忽略目录 target/tutorial-ssh-terminal-port 中完整参考复用实际生产契约，经
Java 21 javac --release 21 -encoding UTF-8 -Xlint:all 编译通过。生产端口待
用户手写，本轮只更新文档和忽略参考，未创建验证日志或修改生产代码。

用户已写入 SshTerminalPort，指定 JDK 21 执行
mvn -B -pl linkssh-execution -am compile 通过。下一手写块为包内协作者
SshTerminalRegistry，不新增接口或模块。预留和活动通道共同计入容量，同一
父连接原子预留一个终端；同调用者重复预留返回 ALREADY_OPEN，其他调用者
统一不可访问。预留只记录上层已验证的身份，不替代父连接归属校验。
register 仅接受当前 reserve 原对象，find 校验终端调用者；release 仅释放未登记
且已完成候选资源回收的占位，remove 仅在实际通道关闭完成后移除原登记。
旧对象或等值复制对象不能清理后来资源。网络操作不在注册表同步锁内执行，
锁仅保护短索引操作；find 是快照，后续通道仍须处理并发关闭/父连接失效。
类本身不会关闭通道、终止后台任务或自动过期，应用服务及适配器必须落实这些
调用时序，不宣称单凭内存登记已完成资源生命周期或授权。
忽略目录 target/tutorial-ssh-terminal-registry 的完整参考经 Java 21 编译、
所有权/容量/失败释放/活动保护/旧结果隔离及 32 个虚拟线程并发单连接预留检查
通过。通道为替身且断言注册表不调用网络方法，非真实通道或 Spring 装配验证。
生产注册表待用户手写，本轮未修改生产实现或生成验证日志，既有修改保持原样。

用户已写入 SshTerminalRegistry，助手补六项实际 JUnit 回归，验证打开中/活动
共同计额、不同调用者不泄露、等值复制对象拒绝、失败占位释放、迟到注册/释放
不影响新资源、32 个虚拟线程同连接竞争只有一胜及不同连接竞争不超全局容量。
注册表测试同时断言不访问通道方法。与四项数据块回归合计十项通过，无失败/
错误/跳过，命令为指定 JDK 21 的 mvn -B -pl linkssh-execution -am
-Dtest=SshTerminalRegistryTest,SshTerminalDataTest
-Dsurefire.failIfNoSpecifiedTests=false test；未执行 SSH 网络操作。
为落实 2.48 已记录的父连接归属前置，下一手写块为包内 SshSessionOwnership。
它只保存可信调用者与 SSH 连接关联，不持有通道、凭据或终端索引，与终端注册
表的资源职责不同。网络连接前原子 reserve，查找时隔离其他调用者，资源回收
后按原对象 release；连接中和已连接共同计额，容量范围 1..1024。归属不代表
连接存活，后续终端打开仍检查实际父连接并协调断开竞争。
本步尚未改现有连接命令、Controller、应用服务或 Bean 装配，因此创建该组件
不会自动启用归属校验；后续须一次改齐可信身份传入与连接成功/失败/断开清理，
不保留绕过身份的兼容入口，终端路由在这些接入和测试完成之前不开放。
忽略目录 target/tutorial-ssh-session-ownership 的完整参考通过 Java 21 编译、
访问隔离/拒绝覆盖/旧对象隔离及 32 任务容量竞争检查。生产组件待用户手写。
本轮只改测试与文档，未改生产实现、未新增依赖或日志，已有修改及暂存保留。

用户已写入 SshSessionOwnership，助手补六项实际 JUnit，覆盖跨调用者隔离、
禁止覆盖、容量及释放恢复、复制/迟到对象隔离、32 个虚拟线程同连接竞争单一
归属、不同连接竞争不超容量、非法输入及脱敏。与注册表六项、数据块四项合计
十六项，指定 JDK 21 执行 mvn -B -pl linkssh-execution -am
-Dtest=SshSessionOwnershipTest,SshTerminalRegistryTest,SshTerminalDataTest
-Dsurefire.failIfNoSpecifiedTests=false test 通过，无失败/错误/跳过。
已核对门面、应用服务、Controller 及装配，旧链路仍未使用归属组件。下一块
需一起迁移 ConnectCommand、findStatus、disconnect 的可信身份参数，以及
应用服务、Controller、装配和测试；身份复用 CallerSession 解析，不从正文绑定，
不保留无身份兼容签名。容量/占位拒绝须明确表达，失败连接、自然断连、关闭
失败时的资源与归属清理须一起核验，不以组件测试冒充授权已接通。本轮未修改
生产代码或新增验证日志。

### 2.56：连接归属整体接入参考已验证，生产待手写

本轮继续同一连接生命周期块，公开门面 ConnectCommand、查询与断开显式接收
可信 UUID；Controller 复用 CallerSession，不修改请求 JSON、不保留无身份重载。
应用服务独占 SshSessionOwnership，连接中计额，单连接锁内二次核对原归属，
避免预留发布后被先行清理的迟到连接继续打开资源。全局索引锁不包裹网络调用。
占位拒绝由 Busy/EXECUTION.SESSION_BUSY 表达，不冒充底层客户端不可用。

失败或查询发现底层终态时先 disconnect，再 release；清理失败保留归属和异常，
主异常与清理异常同时发生时保留 suppressed，不吞原因。显式关闭对缺失或其他
调用者的连接幂等无操作，查询统一为空。容量与关闭预算由部署配置注入，复用
linkssh.ssh.timeouts.close；不新增跨模块 internal 引用或 shared-kernel 工具。
当前单连接锁等待不计入底层 closeTimeout，尚未实现中断式取消；自然断连只在
查询或显式关闭时回收，不声称已经有后台清扫。PTY 与前端终端传输仍待后续。

target/tutorial-owned-sessions/check 为 Git 忽略的参考副本，未改动生产实现。
指定 Java 21 执行该副本的 OwnedSessionReferenceTest 共十七项全部通过，
再执行 -pl linkssh-bootstrap -am compile 验证完整后端生产源编译通过。
现有测试包含旧门面调用，须在用户写完后由助手同步适配并运行相关模块及
实际 HTTP 装配回归；上述参考验证不代表生产实现或全量回归已通过。
本轮仅直接更新规划及中英文资源，正文代码在会话中提供完整手写步骤。

### 2.57：实际手写核验未通过，先修正当前连接归属步骤

用户已写入门面、连接应用服务、Controller、配置及前端处理。指定 Java 21
执行 mvn -B -pl linkssh-bootstrap -am compile，实际编译在 Execution 失败：
应用服务静态导入包私有 ApacheMinaSshSessionAdapter.requirePositive，既无法
跨包访问，也违反内层不依赖具体 Adapter 的方向；服务已有私有同名校验，无需
扩大 Adapter 可见性。另发现 disconnect 使用 cleanupTimeout 而非参数
closeTimeout，以及异常清理路径缺少自抑制保护，均由当前教程指导用户修正。

旧测试仍使用无调用者身份的签名，尚未开始适配或执行测试；先恢复生产编译，
再由助手迁移测试及补实际归属、关闭预算和异常保留回归。没有把参考十七项
通过冒充本次实际验证，也未修改生产代码。工作区原有 AD 文件及 Adapter 的
其他手写改动保留，不纳入自动清理或恢复。

### 2.58：实际生产编译恢复，显式断开预算仍漏改

重新检查用户手写，静态导入已删除，清理异常自抑制保护已补齐。指定 Java 21
运行 mvn -B -pl linkssh-bootstrap -am compile，十个 Reactor 项目全部成功。
但 disconnect 锁内仍传入字段 cleanupTimeout，而非本次参数 closeTimeout；
这是行为缺陷，不因编译通过而进入下一层。当前教程只需修正该调用，类注释中
旧 Lombok 构造器说明也仍待删除。未修改生产源码，未运行或宣称旧测试已通过。

### 2.59：连接归属接入实际回归完成，继续终端应用编排

用户已修正显式关闭预算。助手同步四份既有测试的可信身份参数、已登记连接前置
及终态清理语义，并补 SshSessionOwnershipLifecycleTest 八项实际应用回归，
覆盖跨调用者拒绝且不访问端口、禁止覆盖、容量及关闭前不释放、关闭失败重试、
主异常与 suppressed 保留、自抑制保护、终态清理失败及虚拟线程连接/断开竞争。
显式断开测试使用与补偿预算不同的值，避免同值掩盖手写错误。

SshSessionHttpTest 从三十项增至三十六项，覆盖三种入口的缺失/畸形身份拒绝、
双语 Busy 响应，以及真实认证过滤器覆盖伪造 Principal 后，连接、查询和断开
使用一致的后端身份且不削弱 no-store。新增 SshSessionBootConfigurationTest
用真实 SpringApplication 与 application.yml 验证 32 和 5s，未连接个人主机、
数据库或系统密钥链。普通 Spring 装配夹具显式增加测试用 Duration 转换；
已核对 Boot 源码自动提供转换，测试夹具缺失没有误报为生产问题。

指定 Java 21 执行专项及 mvn -B clean verify 均通过；全量共 690 项，
零失败/错误、3 项 Windows 平台条件跳过，包含 Modulith/ArchUnit；各模块
生成的 flattened POM 均不含 revision 占位符。前端新增容量拒绝不登记会话、
不标记结果未知、不自动重试且允许稍后手动连接的回归；npm run build 通过，
npm test 在未修改的认证测试组耗时过长，已终止本任务确认归属的运行器及子进程，
确认停止后改跑四份 SSH 直接相关测试，合计 57 项全部通过，不宣称前端全量通过。
执行命令为 node --test tests/ssh-session-operations.test.mjs
tests/ssh-session-ui.test.mjs tests/ssh-session-api.test.mjs
tests/ssh-session-store.test.mjs。本轮只改测试、规划和 README，未改生产代码。
未创建验证日志或清理用户原有 AD 文件。下一块为终端应用编排，不提前引入 AI。

### 2.60：终端应用服务完整手写块与隔离参考

本轮核对上一块已提交，工作区仅保留两项既有 AD 文件。继续任务 F，提供单个
SshTerminalApplicationService，统一实现 open/write/read/resize/close，复用已有
公开契约、包内 SshTerminalRegistry 与内部 SshTerminalPort，不新增接口模块、
传输协议或框架依赖。父连接可信归属通过既有 SshSessionManagement 查询；
底层连接与通道打开的竞争仍须由后续 Adapter 原子协调，二次查询不能代替它。

打开先校验父连接，再原子占位并调用端口；取得句柄后登记，再确认父连接仍在线。
正常 EOF、不可访问或技术故障触发资源回收，只有底层关闭成功后才释放登记额度；
关闭失败保留已登记句柄。读写/调整尺寸共享私有操作流程，借用输入不负责关闭，
Output 原样交付并由调用方清理。应用层不持有全局或单通道锁等待读取，端口负责
同方向串行和通道关闭竞争，避免等待读取阻塞键盘输入。补偿清理失败保留在
suppressed；清理自身被中断时恢复线程标记，原 InterruptedException 继续传播。

参考代码位于 Git 忽略的 target/tutorial-terminal，指定 Java 21 javac 编译及
TerminalReferenceCheck 共十二个隔离场景通过，包含身份拒绝、计额/重复打开、
空结果及失败释放、父连接打开期间终止、关闭失败与异常保留、输入借用、输出
所有权/EOF、读取不阻塞写入、打开中并发及补偿中断。仅为参考验证，不代表生产
应用服务或真实 SSH 通道已完成。实际 Execution 及依赖 compile 通过。
本轮只直接更新规划和 README，未修改业务源码。用户手写后先核验并补真实 JUnit，
再继续 Shell/PTY、缓存和资源协调；Adapter 未存在前不提前注册终端 Spring Bean。

### 2.61：作者、类型版本与显式变量类型约束

按用户新增要求同步本地 AGENTS.md 与受版本管理的
docs/development/code-and-build-standards.md：新增 Java 文件的顶层类型必须
在 Javadoc 包含 author、version，since 不替代 version；禁止 Java var，
使用明确类型及泛型，涵盖生产、测试和教程示例。既有代码随相关任务调整，
不附带全仓替换。本地 AGENTS.md 继续由 Git 忽略，不改变既定版本控制约定。

上一轮终端应用服务参考已补作者和版本并改为显式类型，参考检查继续通过；
用户正在手写的生产文件保留，不因更新约束自动改写。当前仍停留任务 F 的
终端应用编排核验，未推进真实通道或增加依赖。

### 2.62：终端应用服务实际核验，先恢复构造预算校验

用户已写入 SshTerminalApplicationService，具有作者、版本及显式变量类型。
指定 Java 21 运行 mvn -B -pl linkssh-execution -am compile 通过。发现构造器
的 requirePositive (cleanupTimeout) 被注释，使 null、零和负数可成为实例状态。
助手新增 SshTerminalApplicationServiceTest，符合最新作者/版本和禁止 var 约束。
实际九项测试中六项通过，覆盖父连接拒绝、跨调用者不访问通道、关闭失败保留
登记并重试、Output 所有权与 EOF 清理、主异常和清理异常保留、读取不阻塞输入；
三项非法构造预算测试失败，明确复现空值和非正数未拒绝。

执行 -Dtest=SshTerminalApplicationServiceTest
-Dsurefire.failIfNoSpecifiedTests=false test 失败，属于生产输入约束缺陷，不修改
测试预期掩盖问题。业务代码由用户手写，本轮仅新增测试并更新文档，指导恢复
构造器校验后重跑当前专项，尚不进入 Adapter 或 Spring 装配。用户已要求不再
处理上一轮参考代码，本轮未读写或执行该参考。既有两项 AD 文件保持原样。

### 2.63：统一 Execution 内时长基础校验的手写方案

用户已恢复终端服务构造预算校验；实际 SshTerminalApplicationServiceTest
九项全部通过。用户要求检查并说明 requirePositive 的统一方式，生产源码扫描
共十一份文件：Execution 八份、Interfaces 一份、Bootstrap 两份。当前块限定
Execution 八份，新增内部 validation.DurationChecks（纯 JDK、无状态、无依赖
注入），只集中非空及正数校验并返回原 Duration，不增加纳秒转换、默认值或上限。
新增内部技术目录职责限定为输入校验，不扩大模块公开 API 或 shared-kernel。

三个服务/Adapter 的重复私有校验方法和五份内联校验同步替换；探测三十秒、
确认五分钟上限仍留对应调用方维护。Interfaces 与 Bootstrap 不引用 Execution
internal；它们的纳秒溢出及本地认证有效期等规则保持原所属模块。本轮提供
完整工具文件和八份精确替换步骤，业务代码仍由用户手写。写完后补工具边界
及既有调用方回归，验证模块架构；本轮不宣称该重构已经完成。

### 2.64：经授权完成统一时长校验与调用方回归

用户明确授权本轮直接执行。新增 Execution 内部 validation.DurationChecks，
只集中非空和正数校验，返回原 Duration。同步替换三个门面、两个应用服务、
确认注册表和两个 SSH Adapter 共八份文件，删除三个私有重复方法；扫描确认
Execution 生产源码仅工具内保留 isZero/isNegative 判断，未新增 var。探测三十秒
和确认有效期五分钟继续由原调用方维护；Interfaces、Bootstrap 与依赖清单未改。

新增 DurationChecksTest 七项，覆盖一纳秒、零、负数、空值、参数描述及巨大正值
不隐式限制/转换；终端应用测试新增三项打开命令预算边界，合计十二项通过。
工具和新测试具有作者与版本信息。复用既有命令、注册表、实际回环 SSH、HTTP
与装配测试验证所有调用链，不以工具测试代替调用方行为。

指定 Java 21 顺序执行最小专项（57 项）、mvn -B -pl linkssh-execution -am test、
mvn -B clean verify 均通过。全量共 709 项，零失败/错误、3 项平台条件跳过；
Modulith 两项及 ArchUnit 十五项通过。十份 flattened POM 均无 revision 占位符。
本轮未创建命令输出日志，既有 AD 文件和用户暂存状态保留，未提交或推送。
本轮直接修改授权仅限本次校验统一，后续 Shell/PTY 业务实现恢复教程手写模式。

### 2.65：真实通道前置的有界输出缓冲手写块

上一块已提交，工作区只保留既有两项 AD 文件。本轮继续任务 F，先提供
infrastructure.ssh.TerminalOutputBuffer 单文件：固定环形容量 1 字节至 1 MiB，
缓存包含已经交付但尚未确认的字节。返回副本不删除数据，read (offset) 显式
确认此前内容后清零释放；拒绝后退到释放区间或跳过尚未交付的位置。相同位置
支持重读，正常 EOF 等尾部已确认才返回。容量为内部资源上限，不是 read 块上限。

生产者追加满载后由条件变量等待确认或关闭，形成背压，不丢旧数据、不扩容；
追加期间没有网络 I/O，实际远端流读取由后续 Adapter 负责。单次追加不与另一
生产者交错；并发读取直接 READ_BUSY，不推进确认。主动关闭清零并唤醒等待方，
技术故障保留首个原异常，不伪装成正常 EOF。读取使用 DurationChecks 校验，
并单独拒绝无法转纳秒的预算；等待计入取得缓冲锁的时间。背压等待由关闭或
中断解除，后续通道生命周期必须保证父连接关闭/取消时清理，不承诺现有 Adapter
已完成父子资源协调或无人消费清扫。

参考位于 Git 忽略的 target/tutorial-output，Java 21 javac 与八个隔离场景通过，
覆盖输入边界、重复读取/确认、环形回绕、EOF 尾部、故障/清零、满载等待及关闭
唤醒、数据到达唤醒、并发读取和中断恢复后再读。当前业务类由用户手写，未改
生产源码、依赖、Spring 装配或传输协议，未运行真实 Shell/PTY。写完后先核验
并补正式 JUnit，再接入 MINA 通道与已有 SessionSlot 的父连接生命周期。

### 2.66：输出缓冲实际核验与正式回归通过

用户已写入 TerminalOutputBuffer。助手新增同包镜像 TerminalOutputBufferTest，
包含作者、版本和显式类型；十五项覆盖容量/预算边界、借用源区间、重复读取、
非法位置不消费、确认前缀清零、环形回绕、EOF 尾部确认、首个故障保留、主动
关闭清零、确认前生产者保持等待、关闭唤醒、并发读取拒绝及中断后恢复、数据
到达唤醒。并发测试在任务实际进入等待后推进，使用有界 Future 等待，并保证
异常路径先关闭缓冲再退出执行器，不连接真实服务器或读取真实终端材料。

指定 Java 21 依次运行最小 TerminalOutputBufferTest、
mvn -B -pl linkssh-execution -am test、mvn -B clean verify 均通过。
完整构建共 724 项，零失败/错误、3 项平台条件跳过；Modulith/ArchUnit 通过，
十份 flattened POM 不含 revision 占位符。生产逻辑未修改，也未执行旧参考代码。
发现用户手写 size/startOffset/deliveredOffset 注释错位，当前教程提供三项精确
替换；功能核验通过不代替可读性修正。本轮仅新增测试和维护文档，既有 AD 和
暂存状态保留。Shell/PTY 通道、父连接资源协调、Bean 和传输仍未实现。

### 2.67：复用既有 SessionSlot 打开真实 Shell/PTY 的手写块

已核验用户修正三个缓冲字段注释。本轮在既有 ApacheMinaSshSessionAdapter 内
提供包可见 openShell (SshSessionId, SshTerminalSize, Duration) 方法，复用父
连接槽监视器协调打开与本地断开/替换，不重新认证、不读取凭据、不增加会话
查询公开 API。MINA 通道仅在同一基础设施包内部传递，尚未实现 SshTerminalPort。

方法确认父连接已认证，创建 ChannelShell 并设置 PTY、xterm-256color、字符
列/行、零像素尺寸及合并错误流；打开失败开始强制关闭候选通道，关闭异常保留
为 suppressed。等待成功后核对父连接仍有效及通道尚未关闭。已有客户端、父
连接与主机密钥校验保持原责任，实际父连接关闭仍由 MINA 关闭子通道；输出泵、
缓存回收和端口包装尚待后续接入，不宣称已经完成整个资源生命周期。

已读本地 MINA 2.20.0 源码确认 verify 使用毫秒、InterruptedIOException 的
线程中断原因。正数亚毫秒预算向上取整为一毫秒，过大预算拒绝；仅底层原因
确为 InterruptedException 时转换，SocketTimeoutException 不冒充用户取消。
预算只约束 MINA 打开等待，不含取得现有槽监视器的时间，端口完整等待控制仍
待整合。通道打开及请求发送不代表服务端 PTY/Shell 请求已全部确认或提示符已到。

target/tutorial-shell 隔离副本 Java 21 javac 编译并通过七个 SDK 替身场景：配置
及不重认证、缺失/未认证连接拒绝、打开和清理故障保留、中断转换、超时分类、
亚毫秒/溢出边界、打开期间父连接关闭。生产方法仍待用户手写，真实回环 Shell
验证未执行；不把替身检查作为真实通道验收。本轮仅直接更新规划与 README。

### 2.68：Shell 打开及父子通道关闭的真实回环验证

用户已写入 openShell，首次检查漏传 setPtyColumns，核验过程中用户自行补齐，
助手未修改业务代码。新增 ApacheMinaShellOpeningIntegrationTest：临时回环
SSH Server 使用运行时生成主机密钥和合成认证材料，客户端固定指纹校验，服务端
使用测试 Command 替身，不启动操作系统 Shell 或执行外部命令。真实协议验证
服务器收到 123 列、37 行和 xterm-256color；第二项验证父连接断开后客户端
子通道 CLOSED、服务端测试 Command 销毁且连接登记移除。两项均通过。

指定 Java 21 执行专项、mvn -B -pl linkssh-execution -am test 和
mvn -B clean verify 均通过；全量 726 项、零失败/错误、三项平台条件跳过，
包含 Modulith/ArchUnit，十份 flattened POM 无 revision 占位符。测试夹具
期间的 MINA API 编译差异已在测试侧修正，不扩大生产可见性，不改写用户逻辑。

本轮仅新增正式测试并同步规划、README，未处理既有 AD 文件或暂存区，未提交。
本次回环只证明 Shell/PTY 请求配置和底层父子通道关闭；尚无输出泵、输入有界
等待、终端端口包装及 Spring 装配，不宣称前端已可执行命令。下一块继续这些
通道资源适配，依然采用教程手写模式。

### 2.69：通道包装先接单次输出搬运任务

上一块已提交，仅保留既有两项 AD 文件。本轮继续任务 F，提供包内
TerminalOutputPump implements Runnable，借用 MINA 合并输出 InputStream 和
TerminalOutputBuffer，逐块搬运原始字节，不自行启动线程、重连、解析字符或
执行命令。单实例只运行一次，临时块使用既有 MAX_BYTES，并在追加和退出时
清零；缓存满时 append 等待消费确认，泵不继续读取后续输出。

正常 EOF 通知 finish；IOException 以 UncheckedIOException 保留原因送入缓冲；
运行异常保留原对象；中断恢复线程标记并保留中断原因，不伪报正常结束。泵不
关闭借用资源，后续通道包装必须先关闭缓冲解除背压，再关闭流/通道解除阻塞
读取，取消并有界等待任务结束。当前尚不代表这些生命周期步骤已经实现。

Git 忽略目录 target/tutorial-pump 的 Java 21 javac 与三个隔离检查通过：
正常字节/EOF 及重复执行拒绝、I/O 故障原因保留、预中断标记和结果保留。实际
生产类待用户手写及正式 JUnit，本轮仅直接更新规划、README，未修改生产代码、
依赖、Spring 装配或现有参考文件，未重复执行已通过且无变动的全量测试。

### 2.70：输出泵正式测试与取消边界验证

用户已写入 TerminalOutputPump，助手新增同包 TerminalOutputPumpTest 八项，
验证空依赖拒绝、有效区间搬运与尾部 EOF、每块及退出清零、重复执行拒绝、
I/O 原因和运行故障保留、零进展拒绝、预中断保留、满载停止读流、中断背压
恢复标记、所有者关闭缓冲后任务退出，以及泵不关闭借用流。并发测试等待任务
实际进入条件等待，并在异常路径关闭缓冲和中断工作线程，避免执行器退出卡住。

指定 Java 21 运行输出泵/缓冲专项共 23 项通过，
mvn -B -pl linkssh-execution -am test、mvn -B clean verify 均成功。
全量 734 项、零断言失败/错误、三项平台条件跳过，Modulith/ArchUnit 通过，
十份 flattened POM 无 revision 占位符。但全量输出存在一次 MINA 后台线程
IllegalStateException: Executor has been shut down；Surefire XML 归属既有
ApacheMinaSshSessionAdapterIntegrationTest，出现在关闭阶段，不是新泵测试，
也未使断言失败。此后台关闭竞争仍待定位，不将构建成功描述为全部运行日志正常。

本轮只新增测试并维护规划与 README，未修改生产源码、依赖、Spring 装配，
未处理用户 AD 文件或执行提交。当前输出泵尚未接到真实通道包装，之后须实现
缓冲/流关闭、任务取消及有界等待，终端 HTTP/传输和页面交互仍未完成。

### 2.71：终端输出资源所有权与关闭教程

当前手写块为包内 TerminalOutputSession，组合已有输出泵和确认缓冲，成功构造后
接管 MINA invertedOut 流并启动一个虚拟线程。正常 EOF 保留待确认的尾部；关闭
依次关闭缓冲解除背压、关闭源流唤醒读取、中断并按剩余预算等待线程退出。
失败保留原始及 suppressed 原因，中断向上传播；不关闭父 SSH 连接。

本对象限用于 MINA 本地管道流，不承诺任意 InputStream.close 均可被预算打断。
构造失败时源流及通道仍由调用方清理，不提前注册 Bean 或接入未完成的端口。
Java 21 参考编译通过，实际 MINA ChannelPipedInputStream 的三项检查覆盖尾部
EOF、空读取阻塞时关闭、满缓冲背压时关闭，均确认读取线程退出；这些是忽略目录
中的参考检查，不等同于生产实现或正式回归。本轮未修改生产源码和正式测试。

既有后台异常栈包含 Windows 异步 accept 失败回调及 MINA NoCloseExecutor，
提示监听器与执行器关闭竞争，完整根因尚未确认。未调整依赖、增加延时或吞掉
后台异常；该项保留待办。完整通道包装、端口装配和前端终端交互仍未完成。

### 2.72：输出包装手写核验发现关闭预算错误

TerminalOutputSession 已写入生产目录，但 remaining 误拼为 reamining，且计算
误写为 budget = (System.nanoTime () - started)，使线程等待使用已消耗时间，
并覆盖原始预算。当前停留本步骤，提供完整 try/catch 替换内容，由用户手写
修正为原预算减去耗时。本轮只维护文档，未修改生产或测试、未运行 Maven，
不把此前参考检查或全量验证作为本次生产实现通过的证据。

### 2.73：输出生命周期包装正式验证

用户已修正 TerminalOutputSession 的剩余预算为原预算减去耗时。新增同包
TerminalOutputSessionTest 八项，验证非法构造/预算不关闭源流、正常尾部重读与
确认、虚拟线程与幂等关闭、实际 MINA 管道读取/满缓冲时关闭、读写关闭原因
保留、关闭源流失败仍终止任务，以及超时不能伪报任务退出并允许后续清理。
受控读取替身在释放闩锁前保持等待，用于核验线程等待使用剩余预算而非已耗时；
所有异步测试最终释放闩锁并等待工作线程结束，不遗留测试任务。

输出包装/泵/缓冲专项共 31 项通过；指定 Java 21 执行
mvn -B -q -pl linkssh-execution -am test、mvn -B -q clean verify 均退出成功。
全量报告共 742 项、零断言失败/错误、三项平台条件跳过，含架构验证。但全量
再次出现 MINA 后台 Executor has been shut down，保留独立待办，不宣称日志
完全正常。本轮仅新增测试和维护文档，未改生产代码、装配或用户已有暂存状态。
输出资源组件完成当前验证，完整通道包装、输入、尺寸调整及传输仍未接入。

### 2.74：有界终端输入写入教程

当前手写包内 TerminalInputWriter，借用已打开 Shell 的同步输入流，最多接受一个
写入任务且不排队；输入块继续由调用方持有，线程只读取最多 16 KiB 的独立副本，
任务退出时清零。AtomicBoolean 表示占用状态，短生命周期锁协调线程发布、启动
与关闭，网络 I/O 和线程等待不占该锁。忙状态保证本次未写入任何字节。

写入等待使用剩余预算，成功只表示整块已交给 SDK。提交后失败、超时或中断时，
先标记停止并中断任务，再关闭当前 Shell，随后使用独立清理预算等待线程退出；
不关闭父 SSH 连接，不自动重放输入。原故障、清理异常及已结束任务的迟到异常
保留因果链；SDK 同步关闭不受线程等待预算强制打断，任务未退出时明确保留清理
失败和线程引用，不宣称副本已清零。普通 close 只停止写入任务，完整通道所有者
负责先关闭 Shell，再回收输入和输出组件。

参考 Java 21 编译及七组隔离检查通过，覆盖完整写入/flush/副本清理、并发拒绝、
I/O 原因、超时关闭、中断、非法参数及清理失败后再次回收。检查使用 SDK/流替身，
不等同于真实 MINA 输入回环或生产实现通过。本轮仅维护文档和忽略目录中的参考，
未修改生产、正式测试、依赖或装配，未重复运行全量 Maven。完整通道、尺寸调整、
端口装配和前端终端仍待后续步骤。

### 2.75：输入写入器正式回归与共享时长契约收尾

用户已写入 TerminalInputWriter，并将 positiveNanos 提取到 DurationChecks。
新增同包 TerminalInputWriterTest 九项，验证完整写入/flush、调用方材料所有权、
虚拟任务副本清零、重叠输入拒绝及成功后再次写入、写入和 flush 失败原因保留、
超时关闭及迟到失败、中断清理、非法参数与预中断、不可用状态，以及清理失败
时不提前清零仍在使用的副本、释放后再次回收。异步测试使用闩锁并在 finally
释放任务及等待清理，不依赖个人服务器；SDK/流替身不等同于真实 MINA 输入回环。

Java 21 输入/既有时长测试共 16 项通过，Execution 及依赖测试通过，
mvn -B -q clean verify 退出成功；全量报告共 751 项、零断言失败/错误、三项平台
跳过，十份 flattened POM 无 revision 占位符。模块测试阶段再次出现既有 MINA
后台关闭异常，该待办未修复。助手仅新增测试与维护文档，未改生产或暂存状态。

共享 positiveNanos 仍写死 Terminal input 描述，类注释也仍声称不做单位转换。
当前提供完整 DurationChecks 手写替换：参数采用 duration/parameterName，复用
requirePositive 并保留溢出 cause，补齐 Javadoc；输入的构造、write、close 三处
分别提供固定清理/写入/关闭参数名称。该签名和调用点尚未写入，不把当前构建
结果描述为后续手写改造已通过；待用户完成后补对应转换契约测试再接完整通道。

### 2.76：共享纳秒转换契约验证与输出调用点收拢

用户已同步 DurationChecks.positiveNanos (Duration, String) 和输入构造、写入、
关闭三个调用点。补充转换的最小正值、秒与纳秒精确结果、Long.MAX_VALUE 纳秒
上界及刚超出上界的溢出 cause、空参数、非正数等六项实际测试；时长测试十三项，
与输入九项合计二十二项通过。保留 requirePositive 不限制业务时长上界的语义。

Java 21 执行 Execution 及依赖测试和 mvn -B -q clean verify 均退出成功；
全量报告共 757 项、零断言失败/错误、三项平台跳过，含十五项 ArchUnit 和两项
Modulith；十份 flattened POM 无 revision 占位符。模块测试仍复现既有 MINA
后台关闭异常，本次全量未再次匹配到该异常，不据此宣称已经修复。

本轮仅修改测试和文档，未改生产或用户暂存状态。TerminalOutputBuffer.read
和 TerminalOutputSession.close 仍各自重复正数及纳秒溢出校验，当前提供这两处
完整代码块替换，统一调用已验证的共享方法，保留安全参数名称、读取参数规则和
剩余预算计算。两个输出调用点待用户手写，未宣称本次构建已验证后续修改。
完整通道包装、尺寸调整、真实 MINA 输入回环和端口装配仍待后续步骤。

### 2.77：输出预算替换核验发现计时起点遗漏

两个输出类已调用 DurationChecks.positiveNanos，但 TerminalOutputBuffer.read
漏保留 long started = System.nanoTime ()，后续剩余预算表达式仍引用该变量。
指定 Java 21 执行五个终端/时长专项时在生产编译阶段失败，定位到该文件
191 行，测试未执行，不将此前 757 项记录作为当前生产实现通过的证据。

当前停留本步，提供 read 方法开头完整替换块，恢复位于读取占用和锁等待之前的
单次计时起点。TerminalOutputSession 第 100 行另有空行尾随空格，提醒用户
清除。本轮仅维护文档，未修改生产或测试、未继续全量构建或通道包装，保留
用户暂存状态和两个既有 AD 文件。

### 2.78：输出预算修复验收与通道组合教程

用户已恢复 TerminalOutputBuffer.read 的单次 started 计时起点，并清除输出会话
尾随空格。Java 21 五个终端/时长专项 53 项通过；Execution 及依赖测试通过，
mvn -B -q clean verify 退出成功。全量共 757 项、零断言失败/错误、三项平台
跳过，含十五项 ArchUnit 和两项 Modulith；十份 flattened POM 无 revision。
本轮未再次匹配到既有 MINA 后台关闭异常，不据此将该待办标为修复。

当前手写包内 ApacheMinaTerminalChannel，实现 SshTerminalPort.Channel，
成功构造后接管已打开 Shell，组合现有输入/输出组件。构造失败仍由端口适配器
回收候选 Shell；不重新认证、不取得父连接关闭权、不添加 Spring Bean。
读取保留正常 EOF 尾部；尺寸请求复用 MINA sendWindowChange，并使用独立锁
串行化本地提交，像素尺寸为零。该 SDK 方法无可等待写入 Future，尺寸预算仅
约束本地锁等待及提交前检查，不强制打断同步提交，不承诺服务器确认。

主动关闭分别尝试 Shell、输出、输入和 CloseFuture，等待共享剩余预算；即使
预算耗尽也以最小正数触发组件必要取消，失败仍尝试其他清理。收集中断及各阶段
故障，恢复中断标记，优先传播 Error/中断，保留 suppressed。SDK 同步 close
不受等待预算强制打断，清理失败仍允许再次 close。父连接断开、自然退出的有界
尾部保留、模块停止触发清理仍须在后续端口适配器接线，当前类不能独立交付。

参考 Java 21 编译及七组组合检查通过，使用 SDK 替身和实际 MINA 本地管道，
覆盖输入输出/尺寸组合、EOF 尾部、关闭失败后其余资源清理、预中断、尺寸锁等待
超时、Shell CloseFuture 未完成及构造参数边界；不等同于真实网络通道回环或
生产实现通过。本轮只维护文档及忽略目录参考，未改生产/正式测试/装配/依赖，
未操作已有暂存状态及两个 AD 文件。端口、真实 MINA 输入回环和前端传输待完成。

### 2.79：通道组合正式测试发现关闭期间输入缺口

用户已写入 ApacheMinaTerminalChannel。新增同包正式组合测试九项，使用实际
MINA 本地管道和 SDK 替身，覆盖输入输出及尺寸组合、结束后尾部确认、Shell
关闭失败后其他清理、预中断恢复、尺寸串行及锁等待超时、尺寸提交失败原因、
未完成 CloseFuture 和再次清理、参数边界，以及关闭开始后拒绝新的输入。

Java 21 指定 ApacheMinaTerminalChannelTest 执行结果八项通过、一项失败，
无错误或跳过。失败用闩锁固定 Shell.close 尚未返回的阶段，随后新输入实际
返回 WRITTEN，预期 TERMINAL_NOT_AVAILABLE；根因是通道 write 直接委托，
未读取 close 开始时设置的 closing。本缺口来自上一版教程示例，并非用户手写。
当前停留本步骤，给出完整 write 方法替换：关闭分支复用既有参数/时长及数据块
校验后拒绝输入，正常分支仍委托输入组件。测试同时约束关闭分支的非法参数契约。

助手仅新增测试及维护文档，未修改生产或暂存状态；失败测试释放关闭闩锁并回收
线程，不为掩盖缺口降低断言。未继续全量构建或端口接线，757 项只作为此前记录。
已有后台 MINA 关闭待办及真实网络回环尚未完成，不宣称通道已通过当前验收。

### 2.80：真实终端回环发现协议关闭缺口

用户已修正 write 的 closing 分支，原九项组合测试实际通过。新增真实 MINA
终端回环三项，强制校验主机指纹、认证并使用合成字节回显 Command，不执行
操作系统 Shell。已验证字节往返、字符尺寸到达服务端和远端退出后尾部读取。
测试夹具最初误把通道打开当作服务端 Shell 已启动，已用队列和启动闩锁修正，
没有增加固定延时或修改生产来适配测试。

当前生产代码三项回环一项通过、两项失败：主动关闭和输入失败后，本地句柄
close (true) 直接强制释放，保留父连接时服务端 Shell 未在预算内销毁。核对本地
MINA 2.20.0 源码，立即关闭分支跳过 SSH_MSG_CHANNEL_CLOSE；正常协议关闭
必须先 close (false)，只有失败或等待预算耗尽才 close (true) 补偿。此缺口来自
此前教程选型，并非用户手写；当前停留本块，不继续端口装配或全量构建。

本块新增包内 TerminalShellClose，begin 请求协议关闭，awaitOrForce 使用剩余
预算等待并在失败时强制清理，补偿故障保留 suppressed。通道主动关闭与输入
失败清理共同复用；输入清理的线程等待与协议关闭等待共享独立清理预算，不能
强制中断 SDK 的同步关闭调用，也不能将强制释放等同于远端任务已终止。

正式测试已同步预期协议关闭，并保留超时强制清理断言；生产尚未修改。忽略目录
中的修正参考经 Java 21 编译，在正式测试夹具上三项真实回环和十八项输入/组合
检查全部通过，含父连接保留后重新打开 Shell；这是参考替换的验证，不能作为
当前生产通过证据。助手只修改测试与文档，未修改生产、依赖、装配或暂存状态。
端口生命周期接线、既有后台关闭竞争及前端终端仍待后续处理。

### 2.81：Shell 协议关闭正式验收

用户已写入 TerminalShellClose 并同步主动关闭与输入失败清理。Java 21 实际
运行三项真实 MINA 回环及十八项输入/通道组合全部通过，确认字节原样往返、
字符尺寸到达服务端、正常结束尾部确认、主动关闭和输入失败后远端 Shell 释放，
父连接保持可用且能重新打开 Shell；服务端使用测试回显器，不执行系统命令。

新增 TerminalShellCloseTest 九项，验证协议关闭优先、启动失败与强制补偿失败
因果链、已关闭 Future 与耗尽预算、剩余预算等待、超时强制清理仍报告失败、
SDK 等待失败、空 Future，以及实际 MINA CloseFuture 等待期间中断标记保留。
中断测试等待工作线程真实进入 SDK 的限时等待，再中断并完成 Future，最终回收
工作任务。共享关闭及输入/通道/回环专项合计三十项通过。

mvn -B -q -pl linkssh-execution -am test 与 mvn -B -q clean verify 均退出成功。
全量共 778 项、零断言失败/错误、三项平台跳过，含十五项 ArchUnit 和两项
Modulith；十份 flattened POM 无 revision 占位符。全量再次出现既有
ApacheMinaSshSessionAdapterIntegrationTest 后台 Executor has been shut down，
该监听器关闭竞争仍保留独立待办，不把本次远端 Shell 释放修复等同于该问题修复。

本轮只新增测试及维护文档，未改生产、依赖、Spring 装配、用户暂存状态或已有
AD 文件。当前底层终端通道完成上述验收，端口适配器尚未实现，父连接断开、
自然退出尾部有界保留、模块停止触发回收及前端传输仍待接线，暂不注册新 Bean。

### 2.82：Windows NIO2 后台关闭竞争完成定位

本轮只定位，不修改业务、测试生命周期、依赖或 I/O Provider。新增独立 JVM
诊断程序及 docs/development/mina-nio2-shutdown-diagnosis.md，保留原始异常栈，
计数处理器只在显式执行的诊断进程中使用并恢复，不用于应用或 JUnit 屏蔽异常。

Java 21.0.4、MINA SSHD 2.20.0、Windows 实验：仅启动/关闭默认 SshServer
100 轮，无 SSH 客户端或握手，复现十次同栈异常；直接 JDK NIO2 外包
NoCloseExecutor 的五百轮复现一百五十次，二十四次观测到包装已关闭而真实池
尚未 shutdown；同类真实池直连的五百轮对照未观测异常。早期另一次 server
实验为十一/一百，计数受时序影响，不将对照零次解释为一般性无风险证明。

核对实际依赖与 JDK 源码：监听器关闭取消 accept；JDK 关闭 group 的执行器
使 NoCloseExecutor 包装立即变为已关闭/终止；迟到 IOCP AcceptTask.failed
仍间接派发回调，NoCloseExecutor.execute 状态检查抛 IllegalStateException。
保护包装的终止不代表底层线程池及 IOCP 完成通知已全部排空。原异常属于测试
服务器 accept 分支，Surefire 的 testcase stderr 归属不能精确定位上一轮后台
回调；负向认证或终端业务不是复现必要条件，共享测试定时线程池也不是必要条件。

上游 SSHD-1065 记录同类 Windows ReadTask 链路，当前页面未列修复版本；该
记录不能代替当前版本复现，也不能证明任意升级即可修复。生产客户端没有本次
accept 分支，但不据此断言其他客户端回调完全不受影响。定位状态更新为已定位、
修复待选型，未用固定延时、异常屏蔽或删除负向测试掩盖。业务进度仍在端口接线前。

本轮验证为诊断源文件 Java 21 实际执行三种模式和 git diff --check，未改生产
或测试、未重跑全量 Maven；此前 778 项仅保留原验证记录。独立程序退出成功只
表示实验完成，不表示后台故障已经修复。两个既有 AD 文件与暂存状态保持原样。

### 2.83：跨平台 SSH 传输修复选型与教程准备

用户要求手把手修复已定位关闭竞争，并明确未来适配 macOS。创建 ADR-0013，
保留 SSHD 2.20.0，统一显式使用官方 sshd-mina 后端及当前验证的 mina-core
2.0.31；不按 OS 分支配置传输，不复制 JDK 内部类或第三方执行器实现。

Maven 仅下载候选依赖供参考验证，未修改生产 POM 或全局 Maven/Java 配置。
参考 MINA 服务器启停五百轮零后台异常；参考客户端工厂与实际测试夹具十二项
回环通过，保持固定主机指纹拒绝等安全契约；按现有模块清单生成 Windows
精简 Runtime 后，同样十二项通过。两个新增 JAR 无随包 DLL/SO/dylib，静态
Java 模块结果被 java.se 覆盖，但不把这些检查当作 macOS 或全部可选功能通过。

macOS Intel/Apple Silicon 必须运行核心 SSH 回环、关闭、精简 Runtime 和桌面
交付验证，当前无实机结果。macOS 专用 Runtime/本地库与 Keychain 继续沿用
原平台规划；纯客户端仍排除 Java 后端和新传输依赖，不改变双交付边界。

本次教程手写块为根 POM 版本/依赖管理、Execution 实际依赖和包内
SshIoTransport 工厂。当前尚未写入；下一小块同时接入唯一生产客户端入口与
六个测试服务器入口，补工厂选择断言，再跑正式模块、架构及全量验证。
助手本轮只维护 ADR/规划/说明和忽略目录中的参考，没有修改生产、正式测试、
暂存状态或两个 AD 文件；不得把参考零异常或原 778 项记录描述为生产切换完成。

用户指出 LinkSshLocalApiSessionInput 第 33 行协议常量重复的 TODO。只读核验
确认 TOKEN_LENGTH=32 在 Java 初始化读取和会话校验重复，过滤器还硬编码
Authorization 长度 71；Rust 初始化、就绪和关闭适配器也各自表达对应协议值。
该问题已按用户授权完成维护风险收拢：Java 在 session 包内以 LocalApiProtocol 集中同一
协议定义，令牌长度、十六进制长度、授权头长度及帧长度按依赖关系派生；启动、
就绪和关闭分别命名 MAGIC/VERSION，不因版本当前均为 1 而强制联动。Rust
在 bundled 专属协议组件中集中对应定义，保持纯客户端条件编译边界。Java/Rust
通过同一份无真实秘密的协议测试样本核验，不仅各自引用各自的常量自证正确。
独立断言协议字节的测试样本不机械替换为生产常量；凭据 DEK 等无关的 32 字节
定义不合并。Java 初始化读取、会话校验、过滤器、就绪和关闭组件均已复用定义；
Rust 令牌写入、就绪读取和关闭发送及对应原生测试模块已同步，移除了原 TODO。
共用 JSON 位于 docs/contracts，Maven 仅加入测试资源，Cargo 仅在测试中读取。
Java 三个新增契约测试验证实际启动读取与 HTTP 认证、就绪发布、关闭读取；
Rust 三个契约测试验证实际启动写入与授权头、就绪解码、进程所用关闭帧。
既有独立字节断言、截断、清理、超时和进程回收测试保留。

Java 21 专项 69 项通过，随后 mvn clean verify 全 Reactor 成功：报告共 545 项，
其中 3 项条件跳过，无失败或错误（含 Modulith/ArchUnit）。Rust --locked
bundled-backend 下四个相关测试目标共 40 项通过；无 feature 与 bundled-backend
两种 cargo check 均通过。npm run package:check、package:verify 通过，打包守卫
12 项通过。生产 Bootstrap JAR 未包含共用样本，Flatten POM 无残留 revision。
未重新生成安装包或便携 ZIP，未改线格式、协议版本、依赖或资源清单；
未修改用户待核验 Controller 或处理无关暂存/删除状态。本项已完成，返回任务 B
原有的控制层复用与确认路由核验，不因此标记 1-6 完成。

原教程 1-7 使用 xterm.js + HTTP 轮询，这是原文事实，不能直接作为 LinkSSH 的
技术选型结论。此前“必须按原文轮询”及未评估直接指定 WebSocket 的口头安排
均不构成已批准决策。进入终端阶段时按上述约束评估并记录传输 ADR，首版即可
采用评估后的方案，无需先照搬轮询再重构；Domain/Application 不依赖传输协议。
2-1、2-2 正文当前未在本地找到，不能仅按目录标题编造接口、实现步骤或完成状态。
第二章后续 ReAct/上下文/记忆等目录条目不提前展开；尤其多 Agent 不属于当前范围。

### 已完成的项目扩展与本轮范围边界

系统密钥链与加密凭据文件、双制品构建、Windows 便携 ZIP、本地随机端口认证、
一体版 CSP、正常优雅退出属于 LinkSSH 的安全/交付适配，不新增原教程课时，
不计入“1-6 已完成”。保留已实现内容，后续只处理阻塞当前功能的真实问题。

A 只做失效后的安全收口，不实现自动轮换，不延长三十分钟有效期，不关闭认证。
安全红线继续适用；若现有认证/信任/凭据实现暴露真实阻塞问题，在当前块修复并
记录原因，不借此重启完整安全平台建设。自动轮换、纯客户端 CSP 与远程认证、
安装器/无 JDK 独立环境验收、活动任务退出排空、日志异常整体迁移及其他平台
凭据 Adapter 单独待办，当前不作为 A→J 主线的新增前置任务。
不按代码行数或历史小步数量计算百分比，也不在未确认学习时间前承诺日历工期。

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

用户已手写新增/编辑表单、弹窗及侧栏入口，中英文资源已加入，前端构建和既有
10 个测试通过；这些测试尚不代表表单交互或真实保存链路验收。体验评审发现普通
表单要求用户填写凭据 UUID、预期指纹不可接受，暂停删除入口，先按已接受的
ADR-0009 补齐主机新增可用性。

目标：连接配置可离线保存；凭据引用由系统生成/选择，缺少凭据时连接前补齐；
首次连接读取并由用户确认主机身份，之后固定校验，变化不自动覆盖。普通配置
更新不授予信任，地址或端口变化清除信任。实际 SshConnectionTarget 继续要求完整
凭据引用和固定指纹，不能把未配置状态直接交给 SSH Adapter。

实施顺序为：SshEndpoint 值类型提取及现有校验复用 → Host/SQLite/HTTP 离线配置
与连接前条件检查 → 公钥探测和短期信任确认 → 受保护凭据入口与失败补偿 → 前端
普通用户流程。使用现有模块，不新增上下文；不为未发布的旧接口和开发数据设计
兼容，本次按用户明确要求直接重写未发布 V1。业务代码继续由用户手写，文档由助手同步，专项测试按教程约定处理。

凭据录入允许受控控件及一次提交的短期秘密载体，不允许进入全局状态、日志或
持久化偏好；WebView 字符串不承诺可靠清零。入站秘密解析、授权、来源约束、本地
受控会话和远程 TLS 是入口交付条件，具体边界见 ADR-0009。现有密码文件加密
方案不变。上述业务调整当前尚未实现，不得将规划状态当作已支持离线保存。

ADR-0009 的首个代码小步已完成：用户新增 SshEndpoint，现有 SshConnectionTarget
复用地址校验，仍强制要求凭据引用和固定指纹。使用项目 Java 21 运行
mvn -pl linkssh-host -am test，90 个测试全部通过。下一小步在 Host 内部领域包定义
HostKeyTrust，表达绑定地址、端口、密钥类型和指纹的信任事实，再由 Host 聚合管理
其缺失和失效；不提前开放任意客户端指纹写入或宣称首次信任流程已实现。

HostKeyTrust 已由用户实现，采用 Lombok Getter；助手补充三个领域专项测试，与
现有完整连接目标共 21 个测试通过，验证目标绑定、用户名独立、值比较及非法输入。
此前为历史指纹增加的还原兼容已由用户否决：项目尚未发布，撤销兼容设计。
已移除 restorePinnedFingerprint 的两个专项测试及业务兼容工厂，剩余三个领域测试
通过。新 HostKeyTrust 必须具备真实密钥类型和指纹，
Host 中缺少整个信任记录才表示尚未确认，不再将密钥类型建模为 Optional。

当前直接重写 Host 及受影响的公开门面、应用服务、SQLite 映射、HTTP DTO、前端
调用和测试，不保留 Deprecated 方法、旧重载或新旧双轨。保持教程模式，但按可
验证的完整改动块组织，不通过长期兼容层维持旧调用。此前 32 个测试通过仅为
旧实现核验结果，不代表新模型已实现。不得自动清理开发数据库或凭据；需要重建
时先明确具体目标。用户随后明确要求本次未发布 SQL 直接重写 V1，作为当前基线规则的例外。

用户已按新模型重写 Host，无旧重载；Java 21 独立领域编译通过。当前同步 Host
公开门面、应用服务和 SQLite 行映射/SQL：创建与普通编辑仅接收名称及 SshEndpoint；
详情只返回配置和派生准备状态，不暴露凭据正文。连接准备查询以同一配置快照返回
完整目标或缺少条件，主机不存在仍为 Optional.empty，避免 Execution 从展示 DTO
拼装连接目标。HostKeyTrust 不跨模块暴露。数据库计划增加密钥类型列并允许凭据
引用及完整信任记录缺省，禁止半条信任数据；本步仅恢复生产代码编译，后续同步
迁移、测试和 Execution/HTTP/前端，不宣称已具备运行时离线保存能力。

经用户授权，本步已直接落地 HostManagement、HostApplicationService、HostRow
及 SQLiteHostRepository 四个文件。Java 21 下 mvn -pl linkssh-host -am compile
通过，未改动全局 Java 环境。普通创建/编辑仅接收名称和 SshEndpoint；详情返回
派生准备状态，prepareConnection 返回缺失主机、Pending 或完整 Ready。行映射
不再从完整连接目标取值，SQL 已同步密钥类型列，并拒绝只有算法或只有指纹的
半条信任记录。未新增兼容方法、模块或依赖。
当前只通过 Host 生产代码编译；原测试、其他模块调用方及数据库结构仍待同步，
没有运行全量测试或架构验证，不启动后端、不执行数据库写入或迁移。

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

### 第 1-6 节历史验收记录（当前进度以第 11 节为准）

用户授权直接完成剩余适配，并明确当前未发布 SQL 直接重构。现已同步 Host、
Execution、HTTP、React 与中英文资源，删除旧 UUID/指纹必填入口，不保留兼容重载。
V1 直接创建新结构，无 V2；凭据引用可缺省，密钥类型和指纹必须同时存在或同时
缺省。实际旧开发库不会自动升级，已执行旧 V1 的库需要显式重建或使用全新数据
目录，不自动删除、不 repair 绕过校验、不改系统密钥链。

普通配置请求只含 displayName、hostname、port、username。查询响应返回派生的
credentialConfigured、hostKeyTrusted，不返回秘密。Execution 从 prepareConnection
获得同一快照的 Ready 或 Pending；后者转换为 ConfigurationRequired，HTTP 409
返回 EXECUTION.CONFIGURATION_REQUIRED 和两项缺失条件，不访问 SSH 端口、
不把待配置状态当成存储故障，也不返回未注册会话为已连接。

验证：独立临时源码副本 mvn clean verify 成功（372 项测试，0 失败，3 项按条件
跳过），包括真实 SQLite、HTTP、回环 SSH、Modulith、ArchUnit；仓库原地 clean
被正在运行的旧 Bootstrap JAR 占用阻塞，未关闭用户进程。前端 npm run build 和
npm test 通过（10 项，含两个父测试）。浏览器在独立端口、临时数据库核验空表单
校验、离线新增、编辑回填、更新后刷新持久化及英文表单，未捕获控制台 error。
临时验证服务已停止；构建仍保留既有约 500 kB 包体积提示。

当前完成的是离线配置闭环，不代表能从新配置直接 SSH 登录。受控凭据录入、
首次公钥探测与信任确认、前端连接操作和第 1-7 节终端交互仍待后续教程。

接下来按用户确认的“新增并成功登录”闭环推进，首轮只做密码认证，不提前扩展
私钥管理界面。先交付 Execution 的 SshCredentialManagement 公开门面、密码保存
应用实现和 local-windows 装配，复用现有 SshCredentialStorePort/PasswordCredentialMaterial，
由后端生成 CredentialReference，不暴露 internal 材料给其他模块。门面明确临时
数组的所有权：调用方清理原数组，应用清理自己创建的材料；成功后才返回引用，
异常链不吞掉，不自动重试。补偿删除仅为后续编排使用，不提前开放删除 HTTP。
随后补齐 Host 的受控关联、主机身份确认、入口保护及页面编排，验收真实登录
结果再接终端。本轮密码门面代码当前待用户手写，不能作为已实现登录能力。

密码门面、应用实现及 Windows 装配已由用户完成。助手新增六个纯应用专项测试
通过，覆盖原数组所有权、密码精确保留、内部材料关闭、存储失败不重试及保留
异常链、独立引用、幂等删除和删除失败传播。核验中发现的 delete 占位返回已由
用户修正为存储委托。测试使用合成数组与模拟端口，不访问系统密钥链。
下一教程小步在 HostManagement 增加凭据关联命令及结果，并由既有 Host 应用
服务在写事务中核对目标地址快照、已有引用，再关联保存；不覆盖其他已关联
凭据，同引用重复请求幂等。此操作只接收引用，不接收密码，不开放 HTTP 路由。
跨文件与数据库的失败补偿由后续编排实现，状态未知不自动删除或重试。

主机凭据关联已由用户实现。新增五个应用测试和两个事务代理测试，Host 模块
89 个测试全部通过，覆盖目标快照不符、缺失主机、拒绝覆盖、同引用幂等、参数
校验、存储异常传播、写事务及回滚请求。下一小步在既有凭据管理门面增加
configurePassword，复用保存与删除，不新建一套凭据框架或单方法服务。编排先
保存新凭据，再调用 Host 关联；已知业务拒绝时仅删除本次新引用，删除失败带
cause 向上传播；关联抛异常时提交结果未知，不自动删除或重试，以安全元数据
WARN 记录待核对引用，不提前记录敏感异常栈。该编排不包裹跨资源数据库事务。
configurePassword、装配及对应测试当前仍待下一步实施，尚无密码 HTTP 入口。

configurePassword 与装配已由用户实现。助手更新构造器及 Windows 配置测试依赖，
凭据应用现有 13 个专项测试与一个真实 Windows 装配测试共 14 个全部通过：
验证材料在关联前关闭、关联成功保留凭据、明确拒绝补偿、提交结果未知不删除、
补偿失败保留 cause、存储失败不关联及参数校验。当前没有密码 HTTP 路由或页面
登录入口。下一小步在 Execution 内部定义公钥观察值与探测端口，观察不等于信任；
探测失败保留 cause 通过专用异常传播，中断独立传播，不复用凭据存储异常。
MINA 探测实现随后必须复用安全客户端配置、拒绝认证并验证资源清理，未完成前
不开放前端探测入口。

用户已定义 SshHostKeyProbePort，助手新增三个观察结果和诊断原因测试并通过。
下一教程块实现内部 ApacheMinaHostKeyProbeAdapter：复用客户端工厂，每次探测
独立客户端，采集公钥后 verifier 始终拒绝，不调用 auth、不注册业务会话。使用
有容量上限的虚拟线程任务隔离网络与可能阻塞的 DNS，调用方等待有上限；超时/
中断取消任务，资源清理完成前不释放容量。失败复用现有连接分类器并保留 cause，
不吞异常或提前记录重复栈。适配器代码当前待用户手写，回环 SSH、超时、中断与
资源回收测试待核验，不宣称已探测或信任真实服务器。

适配器已由用户手写。助手新增三个回环集成测试，公钥类型/指纹、零认证请求、
连接关闭、容量拒绝与中断传播验证通过；静默 TCP 对端的等待上限测试失败。
原因是 task.get 使用 timeout.toNanos() 却指定 MILLISECONDS，放大等待时间。
当前停在该步骤，由用户修正为 NANOSECONDS 后重新验收，不推进信任确认或 HTTP
装配。测试使用独立两秒看门狗避免故障导致测试长时间挂起，没有探测真实服务器。

用户已修正为 NANOSECONDS，六个探测契约及回环测试全部通过；随后执行
mvn -pl linkssh-execution -am test 成功，Execution 202 项测试、零失败、两项
POSIX 条件跳过。下一教程块为内部 HostKeyConfirmationRegistry，由用户手写：
短期有界保存探测结果，随机确认 UUID 绑定受控调用者会话及主机；错误调用者不能
消费，正确调用者在有效期内只能消费一次。注册表只负责临时应用状态，不持久化、
不建立信任；配置快照核对与 Host 信任写事务由后续公开用例完成。消费先于写入，
写入失败不恢复令牌、不自动重试，需重新探测确认。尚无确认 HTTP 入口。

确认注册表已由用户手写。助手新增九个专项测试，八个通过，碰撞重新生成测试
失败：循环误检查 callerSessionId，而非刚生成的 confirmationId，可能覆盖已有
记录，或在调用者标识恰好为已有记录键时循环不退出。当前停在修正该判断及删除
未使用的跨模块 Host internal 导入，不推进信任写入。其余已通过测试覆盖原观察
结果、单次消费、错误归属不删除、到期边界、容量恢复、不驱逐有效记录、并发
消费、参数校验及确认标识默认输出脱敏。

上述两处已由用户修正，确认注册表九个专项测试全部通过，Modulith 与 ArchUnit
共 17 项检查通过。下一教程块在既有 HostManagement/HostApplicationService 增加
confirmHostKey、ConfirmHostKeyCommand 和 HostKeyConfirmationResult：仅供已完成
受控确认的应用编排调用，写事务核对完整 SshEndpoint 快照，首次保存完整信任；
相同信任幂等，不覆盖另一份信任，主机不存在与配置变化使用独立业务结果。
命令中的算法与指纹必须来自后端消费的探测记录，不从 HTTP 正文直接构造；
调用者、期限及单次消费由后续 Execution 公开用例负责。该块待用户手写，不新增
服务接口拆分、数据库字段或 HTTP 路由，不代表前端登录已完成。

Host 信任写入已由用户完成。助手新增六个应用测试与两个事务代理测试，Host
全部 97 项通过，覆盖首次信任、相同信任幂等、算法或指纹冲突、地址/端口/用户名
快照变化、改名保留凭据、参数及数据库异常传播。事务测试验证写事务和回滚请求，
不将内存替身视为真实数据库回滚验证。下一教程块定义 Execution 公开门面
SshHostKeyManagement，收拢 probe/confirm 及命令、展示结果、业务拒绝和保留 cause
的探测异常；网络实现和短期确认记录仍保持 internal。代码待用户手写，暂不装配
HTTP；调用者会话必须由可信入口产生，不接受前端自报身份或可信指纹。

SshHostKeyManagement 已由用户手写，六个契约测试全部通过，覆盖超时上界、必需
字段、确认标识默认输出脱敏、观察信息完整性和异常 cause/suppressed 保留。
下一教程块由一个 SshHostKeyApplicationService 完成 probe/confirm 编排：探测
前后读取 Host 配置，检查地址快照及已有信任；验证观察结果属于预期目标后签发
短期标识。确认只消费服务端记录，再委托 Host 写事务保存，不接受前端公钥值。
容量不足返回业务拒绝；带诊断原因的异常继续保留 cause 传播，中断独立传播；
写入失败不恢复标识或自动重试。服务代码待用户手写，Bean 装配和受保护 HTTP
入口仍待后续教程，不把该设计记作已实现登录。

应用编排已由用户实现。助手新增 18 项纯应用测试全部通过，覆盖探测前后状态
变化、观察目标校验、容量恢复、确认归属、单次及并发消费、Host 结果映射、
保存失败不重试及不恢复标识、中断传播和日志标识脱敏。Execution 及其依赖回归
成功，Execution 235 项、零失败、两项 POSIX 条件跳过；17 项架构检查通过。
下一教程块由用户新增 internal.infrastructure.ssh.SshHostKeyConfiguration，在
local-windows Profile 下单例装配探测 Adapter 与公开信任门面，探测无需凭据
解析器；每次探测的客户端仍由 Adapter 自行关闭，不在 Bean 创建时连接服务器。
装配代码待用户手写与专项核验；受保护 HTTP、前端信任交互及真实登录待完成。

首次信任 Spring 装配已由用户完成。新增五个专项测试通过，覆盖 Profile、缺失
依赖、单例、无需凭据解析器、回环探测不认证、跨 Bean 查询确认和容器重建后旧
确认失效；Host 采用公开门面替身，不宣称 SQLite 信任写入到登录全链路完成。
mvn -pl linkssh-bootstrap -am test 成功，Execution 240 项（两项条件跳过），
Bootstrap 96 项（含 17 项架构检查），受影响 Reactor 均通过。
接入受控 HTTP 前，先按 ADR-0005 收紧本地监听：下一教程块由用户在
application-local-windows.yml 配置 server.address=127.0.0.1；开发端口继续为
8081，与现有 Vite 代理一致。配置待手写及重启核验。环回绑定只是网络边界，
短期会话认证、来源校验和 Tauri 随机端口/受控 IPC 仍未交付，不开放凭据入口。

用户已将 local-windows 源配置改为 127.0.0.1。只读核验发现正在运行的 8081
服务仍监听 IPv6 通配地址 ::，运行的是修改前打包的 Bootstrap JAR；target/classes
中的 Profile 文件也尚未包含 server.address。当前不是 YAML 手写错误，而是源码
配置尚未进入运行制品。本步等待用户在原启动终端停止旧服务、重新 package 并
明确启用 local-windows 后重启，再核验监听地址；助手未停止用户进程或修改环境。
监听验证通过前不进入下一层身份认证编码，现阶段仍无受保护凭据 HTTP 入口。

用户已重新打包并重启。只读核验确认新 JAR 内的 local-windows 配置已包含正确
环回地址，target/classes 也已更新；当前新进程仍监听 ::，启动命令未显式指定
local-windows 或 server.address。不能仅凭命令行推断进程继承的全部配置；下一步
通过明确的 --spring.profiles.active=local-windows 和 --server.address=127.0.0.1
启动来消除激活及覆盖歧义，无需再次打包。当前仍待实际监听地址验收，未停止
用户进程或开始认证实现。

已核验当前 8081 仅监听 127.0.0.1，环回绑定步骤通过。下一教程块按 ADR-0005
实现 Bootstrap 包内技术对象 LinkSshLocalApiSession：接收受控启动通道提供的
32 字节随机令牌，只保留 SHA-256 摘要，使用 JDK MessageDigest.isEqual 比较；
有效期为显式正数且最长 30 分钟，普通请求不续期。校验成功返回后端生成的稳定
调用者会话 UUID，错误令牌不关闭合法会话，到期或 close 后拒绝认证并清理摘要。
令牌原数组由调用方清理，内部临时摘要由对象清理。代码待用户手写，尚无令牌
输入通道、HTTP Filter 或前端认证；此对象单独完成不等于入口已受保护，不允许
通过公开 HTTP 领取初始令牌或把其放入参数、环境变量、日志、文件来补齐启动。

本地 API 会话对象已由用户手写。助手新增七个专项测试和既有 17 项架构检查全部
通过，覆盖摘要持有而非原数组持有、稳定/独立身份、错误令牌不关闭合法会话、
有效期边界且不续期、关闭清理、非法参数及并发认证/关闭。未接入 HTTP，未启动
任何新服务或改动当前令牌。下一教程块实现包内 LinkSshLocalApiSessionInput：
从受控 InputStream 读取固定 37 字节帧（LSAS 四字节标识、版本 1、32 字节令牌），
校验格式与截断，构造会话并在所有退出路径清理临时令牌；不关闭调用方的输入流，
不等待 EOF，不做文本转换或读取环境变量。该解析器待用户手写，不直接读取
System.in、不装配 Bean；启动读取的有限等待和失败关闭仍需后续生命周期编排。

用户已把 Bootstrap 按 configuration、directory、session 技术职责整理，沿用该
目录，不扩大包内会话类型的可见性。测试同步到对应包，local-storage 架构准入
同步到迁移后的精确目录生命周期类型，不放开整个 Bootstrap 或业务包。技术
子包不代表新增业务上下文或 Maven 模块。启动帧解析已手写，验证后继续在同一
解析器增加 readWithin 有界等待，失败取消并关闭未交付的迟到会话；流的最终
关闭仍归启动生命周期负责，尚不直接装配 System.in 或开放 HTTP 入口。

已对齐测试包和目录生命周期精确架构准入，六个帧解析测试、七个会话测试、三个
目录配置测试与 17 项架构检查共 33 项全部通过。帧测试覆盖全部 0 至 36 字节
截断、分段读取、不越界读取、不关闭调用方流、格式拒绝、I/O 原因传播及临时
令牌清理。下一步同类增加 readWithin，正数等待上限最多十秒；失败路径取消结果
交付并请求读取线程中断，关闭超时竞争中已完成或随后迟到的会话。输入流可能
不响应中断，不能声称底层读立即结束；流所有者及启动失败退出负责最终资源回收。
代码待用户手写，不改启动入口、不新增可匿名领取令牌的接口。
目录迁移后的 mvn -pl linkssh-bootstrap -am test 也已通过，Bootstrap 109 项零失败，
Execution 240 项两项条件跳过，其余受影响模块通过；未执行本轮 clean verify。

readWithin 已由用户完成，助手新增六个有界等待专项全部通过，连同帧与会话共
19 项通过。使用受门闩控制的输入流验证忽略中断仍按时返回、取消请求、迟到
真实会话关闭与摘要清理；另控制结果交付竞争验证已完成但被放弃的会话关闭。
下一教程块在 session 技术包中新增 LinkSshLocalApiSessionConfiguration，在
local-windows Profile 下显式非懒加载读取受控 stdin，最长等待十秒、会话三十
分钟。InputStream 与会话都由 Spring 管理关闭，会话依赖输入流以保证销毁顺序。
读取失败终止容器初始化，中断恢复标记，不提供匿名或环境变量回退。类待用户
手写；HTTP Filter、来源约束和启动端帧发送尚未完成，当前只编译、不把新增配置
单独作为可用登录能力或受保护入口发布。
本轮 mvn -pl linkssh-bootstrap -am test 已通过，Bootstrap 115 项零失败（含架构），
其余受影响 Reactor 通过；用户已有 local-storage 修改保持原样，没有代为修改。

用户将本地会话配置放入 configuration 包，并将 session 两个技术类型设为 public。
沿用统一配置目录；当前 mvn -pl linkssh-bootstrap -am compile 确认失败，原因是
readWithin 仍为包内方法，configuration 无法调用。下一小步仅把 readWithin 声明
改为 public static，read 与会话构造器/认证方法保持原可见性，不新增桥接接口或
移动回根包。该 public 只服务 Bootstrap 技术装配，不构成业务模块公开 API。
当前停留编译修正，装配测试和下一层认证实现尚未推进，未修改用户生产代码。

用户已公开 readWithin，启动装配六项专项通过：Profile、非懒加载单例、错误帧
终止初始化、超时与中断失败、流释放、会话先于流清理及后续 Bean 失败时清理。
测试替换输入来源，超时/中断装配用例模拟解析器失败，不读取真实 System.in；
真实有界等待由此前独立解析器测试覆盖。下一教程块为 session.LinkSshLocalApiFilter：
仅接受环回请求与 localhost/127.0.0.1 的实际端口 Host，Origin 存在时精确命中
配置白名单，无 Origin 的原生请求仍必须认证；拒绝重复 Host/Origin/Authorization。
Authorization 使用 Bearer 加 64 位十六进制表示的 32 字节令牌，仅协议边界存在
短期头字符串，解码数组用后清理，认证成功包装 Principal 为后端会话 UUID。
过滤器仅在 Bootstrap 使用，不让 Interfaces 依赖 Bootstrap；认证失败返回固定
401、来源失败固定 403，不回显请求或异常。代码待用户手写，尚未注册 Filter、
配置 CORS、发送启动帧或发布敏感入口。
本轮 mvn -pl linkssh-bootstrap -am test 通过，Bootstrap 121 项零失败，含架构检查；
其他受影响 Reactor 通过，未读取真实标准输入或重启用户服务。

用户已实现本地 API 过滤器，新增十个专项全部通过，覆盖来源/Host/Origin/重复
头、原生请求认证、非法与过期令牌、服务端 Principal 替换、数组提前清理、异常
传播和白名单复制；会话装配与架构另 23 项通过。下一教程块完整落实 CORS 及注册：
同一过滤器内先来源检查，再用 Spring DefaultCorsProcessor 校验受限配置，只有
通过校验的真实预检提前返回，实际请求继续认证。Bootstrap 配置仅创建一个
FilterRegistrationBean，映射 /*，读取 local-windows 精确 Origin 列表，不另建
自动注册的 Filter Bean。允许 GET/HEAD/POST/PUT/DELETE/OPTIONS，非简单头只允许
Authorization/Content-Type/Accept，不启用 Cookie 认证，缓存预检五分钟。
上述 CORS 与注册已由用户手写完成。过滤器十六项和 HTTP 装配五项共二十一项
验证通过：合法预检不需令牌且不进入业务，普通 OPTIONS 与实际请求仍需认证，
来源拒绝先于 CORS 许可头，不允许任意方法/请求头；合法来源的 401 保留跨域头。
Servlet 注册验证覆盖单个注册对象、/*、REQUEST 派发和异步支持，不另建 Filter
Bean。mvn -pl linkssh-bootstrap -am test 通过，Bootstrap 142 项零失败，包含
Modulith 两项及 ArchUnit 十五项；未重启用户服务或读取真实 stdin。

下一教程块在 Tauri 原生端实现 LocalApiSessionToken：getrandom 0.4.3 生成 32 字节
令牌，zeroize 1.9.2 管理对象退出时的清理，以 Write::write_all 发送固定启动帧。
不派生 Debug、Clone 或 Serialize，不向 React 暴露通用写入能力；一次初始化发送
失败后不能在同一通道重试半帧。只新增实际使用的原生技术类型，不创建业务模块。
Cargo 依赖、令牌对象及 lib.rs 模块声明已由用户完成，cargo check --locked 通过。
七个原生专项通过，覆盖 Java 兼容帧、短写入、Interrupted 恢复、重复发送、部分
写入失败、flush 失败及 WriteZero，错误来源保留；测试缓冲区退出时清理，不输出
随机正文。测试直接编译内部源模块，不为测试扩大生产 API；未启动真实后端。

下一教程块为原生 LocalBackendProcess，持有当前 Child 和 LocalApiSessionToken。
原生组合根提供可信 Java 和 JAR 文件路径，以 Command 的独立参数启动 local-windows、
127.0.0.1 和随机端口 0，经受控 stdin 立即发送初始化帧并关闭本次写端。Windows
使用 CREATE_NO_WINDOW；开发诊断暂继承 stdout/stderr，不从日志推断服务已就绪。
spawn 只表示进程已创建且帧已发送，不表示 HTTP 已就绪或启动已成功；必须保留
退出检查、后续有界就绪验证和端口发现。初始化失败和所有权丢弃时回收本次子进程，
显式强制回收保留 I/O 错误，Drop 兜底失败记录安全诊断，不清理外部进程。
该对象与模块声明已由用户手写，暂不接入 Tauri run。新增六项 Windows 进程测试，
使用 JDK 21 编译的专用 JAR，不加载 Spring、数据库、密钥链或 SSH，验证路径拒绝、
系统错误保留、参数/启动帧/EOF、停止幂等、Drop 回收、自然退出及多进程隔离。
当前两项通过、四项未通过：std::fs::canonicalize 在 Windows 返回的 verbatim
路径使本环境 JDK 21 的 JAR 主类加载失败。独立同 JAR 对照复现：普通路径正常，
\\?\ 前缀路径 ClassNotFoundException。进程存在和帧写入成功不能视为就绪。

经用户明确授权，本步已修复：Cargo 直接声明 dunce 1.0.5（锁文件已有该传递依赖），
spawn 使用 dunce::canonicalize 解析 Java/JAR 路径，不自行裁剪前缀。cargo check
通过并更新 Cargo.lock 根包依赖记录；--locked 下原生两套专项全部通过，共十三项
（启动帧七项、Windows 进程六项），原先四项失败均已消除，包含带空格的 JAR 路径。
测试使用项目指定 JDK 21 和临时专用 JAR，未启动真实业务后端或访问个人存储。
下一步受控就绪信息与端口发现；正式打包路径、前端认证、轮换及优雅关闭仍待验收。

当前教程块为 Java 就绪发送端 LinkSshLocalApiReadySignal：只在 local-windows
注册，依赖已初始化的本地会话，处理所属上下文的 ApplicationReadyEvent。校验
环回配置及实际端口后，经 stdout 发布一次七字节二进制帧：四字节 LSRD、一字节
版本 1、两字节大端无符号端口（1..65535），不包含令牌或凭据。使用底层 stdout
OutputStream 保留 I/O 错误，不依赖 PrintStream 吞掉异常后的状态判断。
local-windows 关闭 Banner，并以独立 Logback 配置把普通日志转到 stderr，stdout
只承载机器协议。该组件不关闭进程拥有的 stdout，部分发送失败必须终止启动，
不得在同一通道重发。组件与两个资源文件已由用户完成，十项通知专项及两项部署
资源测试全部通过，覆盖完整无符号端口范围、外来/重复/并发事件、非法配置、
部分写入/flush 失败的 cause 与禁止重发、不关闭输出、实际 Banner 绑定和 stderr
Appender。当前解析器可将未加引号的 off 绑定为 Banner.Mode.OFF，不据推测改配置。
mvn -pl linkssh-bootstrap -am test 通过，Bootstrap 154 项零失败，含十七项架构
检查及其他依赖模块回归；未使用真实标准输出发布就绪帧，真实管道联调仍待实施。

下一块在原生进程所有者中管道化 stdout，严格读取并校验该帧，启动总等待预算
初定三十秒；禁止扫描普通日志或跳过未知字节猜测端口。超时、无效帧、提前退出
或后续验证失败均回收本次子进程，不切回固定端口或匿名运行。当前 Rust 尚未
读取就绪信息，不调用 run 启动后端；带认证的 HTTP 验证与完整生命周期仍待验收。

当前手写块先新增原生 local_backend_ready 模块，receive_ready_address 消费当前
子进程的 ChildStdout，并接收自启动开始计算的绝对 Instant 截止时间（剩余不超过
三十秒）。命名读取线程执行 read_exact，容量一的通道传回解析结果，等待方按剩余
预算返回；完整帧在截止时间后才被接收时也拒绝。仅接受 LSRD、版本 1 和非零 u16
端口，构造固定 127.0.0.1 的 SocketAddrV4。读取 I/O 错误保留原始 cause，不等 EOF，
不扫描文本。超时不保证强制中断阻塞读，调用方必须回收所属子进程使管道关闭；
线程句柄丢弃不是取消协议。已检测到用户新增模块和 lib.rs 声明，尚未核验；
进程对象接入仍待完成，按下述最新顺序先落实统一 Endpoint。

用户明确交付类型在构建时确定，并授权当前落实打包配置，采用 ADR-0010。
bundled 一体包仅使用受控 IPv4 环回随机端口，不读取远程地址覆盖；client 纯
客户端包只包含 React/Tauri，物理排除 Java JAR、Runtime 及 SQLite JDBC，并通过
Cargo feature 排除本地启动、令牌和就绪读取代码。不新增模式设置页或运行时
local/remote 切换，也不通过用户配置改变制品类型。

当前先落实两套 Tauri 资源配置、受控 npm 命令、编译守卫及验证。专用后端资源
放入忽略的 bundle-input 目录；一体包缺失 JAR 或 Java 21 Runtime 时拒绝打包。
client 的服务根 URL 后续从外部部署配置读取，允许反向代理前缀，认证材料独立
管理；统一请求层消费对应制品的 Endpoint。既有 VITE_API_BASE_URL 仅用于开发。
local_backend_ready 已手写但未验收，仅属于一体包；现有本地生命周期继续按教程
推进。远程身份认证、TLS、授权和 Vault 仍按原规划独立验收，不回退本地后端。

打包配置现已落地：tauri.bundled.conf.json 与 tauri.client.conf.json 分别声明资源
和安装标识，package:bundled / package:client 共用受控入口并隔离 target 输出。
Cargo 默认无本地后端 feature；bundled-backend 显式启用三个本地模块和 getrandom、
zeroize、dunce 专用直接依赖。build.rs 验证交付类型、feature、资源清单与安装
标识，拒绝裸发布构建和纯客户端夹带后端。说明见 linkssh-desktop/packaging/README.md。

验证：package:check 通过；npm test 二十项通过；package:verify 十二项通过，
含两项实际 Cargo 错配拒绝测试；无 feature 与 bundled-backend 的 cargo check
均通过，本地原生十三项通过。package:client -- --debug --no-bundle 已经实际经
Tauri 构建成功，输出 target/client/debug/linkssh-desktop.exe，未运行该程序。
一体包缺少 bundle-input 输入时正确拒绝，尚未生成完整安装器，不宣称一体包
运行、JNA Runtime 加载或纯客户端远程配置读取完成。两者均不提供模式设置页。

原生就绪读取器现已通过七项真实管道专项：专用 JDK 21 测试 JAR 验证无符号端口、
分段写入、不等 EOF、非法标识/版本/零端口/文本、所有截断长度、超时、非法预算
和晚到结果。bundled-backend 下全部原生二十项通过；默认 client 的 Cargo 测试
构建通过且本地专项不编译运行。测试不访问业务数据库、密钥链或真实 SSH。

当前教程继续一体包进程装配：LocalBackendProcess 的 stdout 改为管道，在同一
三十秒绝对截止时间内完成启动和就绪等待。spawn 返回 (进程对象, SocketAddrV4)，
不增加占位地址或兼容重载；进程仍由既有对象持有，读取失败时沿用 Drop 回收。
返回前检查截止时间及子进程是否已退出，保留读取 I/O 错误；收到就绪帧不代表
完成 HTTP 认证验证或持续存活监测。生产文件已由用户手写；进程 fixture 及返回值
测试已适配，九项通过，包括真实三十秒截止时间、非法就绪及提前退出后的回收，
通过文件锁释放验证资源回收。令牌七项及读取器七项回归通过，共二十三项；默认
纯客户端 cargo check --locked 通过。测试未启动真实 Spring 后端或访问个人存储。
纯客户端仍按 Cargo feature 排除所有本地启动代码，不新增运行时模式切换。

下一手写块是仅 client 编译的 remote_backend_configuration：从原生组合根提供的
connection.json 路径读取 baseUrl，限制八 KiB、拒绝未知字段及缺失/无效 URL。
复用 serde_json 和 tauri::Url，不引入依赖；保留反向代理路径，不接受 URL 内的
用户名、密码、query 或 fragment。只解析 http/https，HTTP 仅供开发联调；携带
凭据的远程入口仍必须完成 TLS、身份认证和授权后才能启用。配置文件不保存秘密。
生产路径约定后续由 Tauri 应用配置目录装配，安装目录不作为可变配置目录。
本块只实现读取与验证，不新增设置页，不实现运行时制品切换；缺失或错误配置
失败，不回退到 localhost 或内置后端。原生 startup、统一 Endpoint 与请求层接入
均待后续验收，不把解析器当作已完成远程连接。

remote_backend_configuration 已由用户手写，七项专项通过，覆盖源地址与反向代理
前缀、首尾空白、缺失文件不创建默认、无效/未知/重复字段、恰好八 KiB 与超限、
协议和主机校验、URL 用户信息及 query/fragment 拒绝。两种 Cargo feature 检查
通过，bundled-backend 下远程专项零项运行（被条件编译排除）。未实际连接远程。

下一手写块为共享原生 BackendEndpoint 输出契约，序列化只含 baseUrl，不含模式、
令牌、进程编号或凭据。from_local 只在 bundled-backend 编译，验证地址必须为
127.0.0.1 且端口非零；load_remote 只在纯客户端编译，复用已验证配置读取器。
无通用任意地址构造入口，交付类型依旧由构建确定。此类型及 lib.rs 声明待手写，
Tauri State、查询命令、前端请求和真实后端生命周期尚未接入，不能因 DTO 已有
便声称统一 Endpoint 链路可用。

BackendEndpoint 已由用户完成，两种制品共五项专项通过：纯客户端序列化保留前缀、
缺失配置不回退、原始校验错误保留；一体包覆盖环回非零端口、非法地址拒绝及
Clone 后仍只输出 baseUrl。远程配置七项回归通过；本轮未启动 Tauri 窗口或网络请求。

下一手写块在 lib.rs 接入纯客户端 setup，使用 app.path().app_config_dir() 的
connection.json 初始化 BackendEndpoint，注册只读 get_backend_endpoint 命令。
配置错误使 setup 失败，不创建默认文件或回退地址；State 保存启动时地址快照，
本期修改配置后重启生效。命令不接受路径或 URL 参数，不提供写配置、Shell 或
文件读取能力，只返回非敏感契约。setup 和命令仅在纯客户端编译注册；一体包
暂保留原行为，待本地资源路径和生命周期装配后注册同名查询，不返回假地址。
生产代码待用户手写，默认配置文件位置由实际 Tauri identifier 决定，裸开发
使用基础 identifier，纯客户端交付覆盖配置使用 com.lavyoung.ai.linkssh.client。
本步不启用远程凭据录入，前端请求层、CSP 和远程认证仍待各自验收。

纯客户端 setup 与 get_backend_endpoint 已由用户完成，双制品 cargo check --locked
通过，Endpoint 与远程配置十项回归通过。已核对所属路径、状态管理和命令条件
注册，但未启动真实窗口，不宣称已验收真实 setup/IPC。仍保留一体包尚未提供
查询的阶段边界，不为它补假地址。

下一手写块为 src/app/api/backend-endpoint.ts 与 request.ts：桌面环境只调用
get_backend_endpoint 并校验返回值，不读取 VITE_API_BASE_URL 覆盖；单个 Promise
缓存启动地址查询（含失败），避免并发反复查询和请求中切换地址。纯浏览器仅在
Vite DEV 使用同源 /api 或非敏感 VITE_API_BASE_URL，生产非 Tauri 环境明确失败。
拼接时保留服务根地址的反向代理路径前缀，原生查询失败不回退代理。Endpoint
错误使用固定外层消息并保留 cause，功能页面不展示原始 cause。请求取消信号在
等待 Endpoint 前后检查并继续传给 fetch；JSON、204 与 ApiError 契约沿用现有实现。
代码待用户手写；后续补前端 mock IPC/失败/前缀测试，真实 HTTP、CSP、认证及一体
包启动装配仍待验收，本块不加入认证令牌或模式设置。

前端 Endpoint 与请求层已由用户完成，新增八项专项通过，覆盖原生 SDK 模拟调用、
并发缓存、前缀和开发覆盖、错误返回、失败 cause 与缓存、开发代理、生产非 Tauri
拒绝及取消。既有 Store 并发测试改为明确等待 fetch 开始，去除地址查询异步前的
时序假设；npm test 二十八项全通过，npm run build 通过（现有产物体积提示保留）。
本轮只修改测试与文档，未启动真实桌面或远程服务。

下一手写块为一体包进程入口新增绝对 application_data_directory 参数，在验证
Java/JAR 后创建并规范化根目录，用独立 OsString 参数传给 Java：storage 指向
data 子目录，credentials 指向 credentials 子目录，不修改环境变量或全局 Java。
Tauri 后续通过 app_data_dir 提供根目录，SQLite 创建和凭据权限/锁继续由 Java
已有装配负责。不自动迁移、删除或覆盖旧开发数据；生产修改与进程测试适配待完成。

数据目录入参已由用户完成，进程专项已同步第三参数和 Java fixture 的五项参数
检查。十二项专项通过，包含中文/空格目录、相对路径拒绝、文件占位拒绝不覆盖、
保留已有数据、不由 Rust 创建凭据子目录及真实三十秒超时回收。两种 Cargo feature
编译通过；仅运行专用 JDK 21 测试 JAR，未触及真实后端和个人存储。

下一手写块在 lib.rs 的一体包 setup 从 resource_dir/runtime/bin/java(.exe) 与
resource_dir/backend/linkssh-backend.jar 定位安装资源，以 app_data_dir 传入绝对
可变根目录，调用 spawn 后创建 BackendEndpoint。仅此时将进程所有权交给 Tauri
状态 Mutex<Option<LocalBackendProcess>>；两种制品共用只读 get_backend_endpoint。
RunEvent::Exit 取出并销毁进程所有者，执行已有强制回收兜底；不宣称这是优雅
关闭或异常终止保障，优雅协议、崩溃孤儿回收和持续监测仍待后续验收。状态锁中毒
时记录固定诊断并恢复所有权以清理。setup 失败不得返回占位 Endpoint，缺少资源
明确失败。一体包仍不能通过远程配置覆盖本地地址。生产代码待用户手写，尚未
启动真实一体包；HTTP 令牌附带、就绪后认证验证及完整 Runtime 打包仍待完成。

Tauri 双制品 setup、共享 Endpoint 查询及 Exit 所有权回收代码已由用户完成，
两种 cargo check --locked、package:check 和 package:verify 十二项均通过。
本轮为编译、源码及构建守卫验证，未启动真实窗口，不宣称 setup、Exit、Runtime
加载和后端认证已实际联调；本地请求仍未附带令牌。

下一手写块仅扩展 LocalApiSessionToken::authorization_header，按已有 Java 协议
生成 Bearer 加六十四位小写十六进制文本，使用 Zeroizing<String> 承载且一次预留
七十一字节容量，避免逐步扩容产生额外正文副本。使用标准格式化写入现有缓冲区，
不派生 Debug/Clone/Serialize，不输出、持久化或加入 Endpoint。对象只负责格式化，
不证明后端已就绪或令牌未过期；可用性与身份边界由进程所有者及后续传输负责。
代码待用户手写，暂不向 React 暴露；后续必须把请求目标绑定到同一本地实例、
禁止认证随重定向或远程地址发送，并完成清理、401 与有效期策略后才能开启敏感入口。

authorization_header 已由用户完成，令牌专项共十项通过（新增三项：固定长度与
前导零/小写编码、启动帧同源令牌、清理临时缓冲区不改变原令牌）。测试使用包内
测试构造数据，不扩大生产构造入口，不在断言输出正文；未通过读取释放后的内存
来伪证 Drop 清零。与 Java 现有七十一字符及 HexFormat 解析契约核对一致，未实际
发起 Java HTTP 认证。默认纯客户端编译通过，不包含本地令牌组件。

下一手写块为 LocalBackendProcess::authorization_header：先查询所属 Child 是否
退出，已退出返回 ConnectionAborted，查询失败传播原始 I/O 错误；存活时委托
令牌对象返回 Zeroizing<String>。不公开令牌字段、不返回裸数组或自动序列化。
这只是进程所有者的受控取用入口，存活不证明认证未过期；最终仍由 Java 拒绝
失效会话。生产改动待用户手写，后续传输仍需目标绑定、重定向拒绝、401/过期和
清理策略，不把此方法当作已接通前端 HTTP，更不启用凭据录入。

进程所有者认证入口已由用户完成，新增三项专项通过：运行时取用与 stop 后拒绝、
自然退出后拒绝、独立进程会话不串用。默认纯客户端编译通过。本轮运行三项最小
专项，未重复执行其余十二项进程测试，不宣称真实 Java HTTP 或 IPC 已联调。

下一手写块新增 BackendAuthorization 协议适配类型与 get_backend_authorization
命令。一体包类型持有 Zeroizing<String>，手写 Serialize 借用 serialize_str，避免
业务代码先复制为普通 String；纯客户端编译为无字段类型并序列化 null，不包含
任何本地令牌组件。该值明确属于受控 IPC 认证传递，不加入非敏感 Endpoint、
设置、日志或持久化；序列化器/WebView 内部短期副本无法保证清零，不声称绝对安全。
查询只接受主窗口身份和托管状态，无 URL、路径或令牌参数。锁、状态或进程故障
记录安全原生诊断，向前端返回固定错误码，不把错误降级成无认证请求。

代码待用户手写，暂未修改前端取用。后续前端按请求短期获取，与同次原生 Endpoint
绑定，不在全局 Store 或持久化缓存中保存，fetch 拒绝重定向；401 不能自动写重试。
只有目标绑定、CSP/权限、过期和真实认证验收完成后才能开启 SSH 凭据录入。

BackendAuthorization 与认证命令已由用户完成，两种制品编译通过。新增序列化
三项通过：client null、bundled 字符串及写出失败不降级 null；仅使用模拟文本，
不输出运行令牌。已核对主窗口注入、状态锁及固定错误分支的源码，真实 IPC 和
窗口拒绝路径未运行，不将序列化测试当作命令授权验收。

下一手写块新增前端 backend-authorization.ts，逐请求调用原生命令，不缓存或
写 Store。调用前从当前原生 Endpoint 构造 /api 根，校验请求 URL 同源、路径属于
该 API 前缀、无用户信息与 fragment；若收到本地 Bearer，额外要求原生 Endpoint
为 http://127.0.0.1 的非零有效端口且 /api 根路径，不接受远程目标或代理前缀。
URL 标准化可能省略默认端口 80，校验按其有效端口处理，不误拒绝合法端口。
null 只表示没有本地启动令牌，不等价远程无须认证。错误响应与非法形状抛固定
外层异常且保留 cause，不回退匿名请求。

request.ts 在地址解析及取消检查后获取临时认证，调用 fetch 前再次检查取消，
认证存在时覆盖该请求 Authorization。所有请求固定 redirect:error（不允许调用方
覆盖）；请求结束 finally 删除临时 Headers 中的 Authorization 并释放局部引用，
不声称清零浏览器内部副本。保留 ApiError/204 语义，401 不刷新或自动重试写操作。
本块生产代码待用户手写，随后适配 IPC mock 和目标/跳转/取消测试；真实 HTTP、
CSP、过期轮换及敏感入口联合验收仍待完成。

前端逐请求认证已由用户完成，新增九项专项通过：逐次 IPC、不沿用调用方本地头、
结束清理、目标主机/端口/路径逃逸拒绝、禁止本地认证远程使用、client null 保留
前缀、原生错误与非法返回阻止 HTTP、401 不重试写入、网络/重定向失败及等待认证
期间取消。既有 Endpoint IPC mock 已适配新命令，npm test 三十七项全部通过，
npm run build 通过（现有包体提示保留）。测试模拟 IPC/HTTP，未证明真实 WebView
重定向行为、Java 认证或窗口授权已联合验收。

下一教程块仅准备实际一体包输入：从当前源码执行 Maven package 得到可执行后端
JAR，复制到被忽略的 bundle-input/backend/linkssh-backend.jar；使用项目指定
JDK 21 jlink 生成 bundle-input/runtime。首个运行镜像模块基线为 java.se、
jdk.crypto.ec、jdk.unsupported、jdk.charsets、jdk.zipfs，并移除调试/头文件/手册，
使用 zip-6 压缩。该列表是待运行验收的宽松基线，不宣称最小镜像或完整依赖已
验证；后续真实启动、SQLite/JNA/SSH 验证后再决定裁剪。保留完整镜像目录结构。

当前 bundle-input 尚未检测到已准备资源，源码修改不等于现有旧 JAR 已更新。
教程命令使用当前 PowerShell 会话的 Java 21，不改全局设置；不覆盖已有目标 JAR
或 Runtime，不删除任何数据。不启动 JAR（它需要受控 stdin），不生成或运行
安装包。本步由用户执行，完成后验证镜像版本、资源预检及 Git 忽略；打包 WebView
Origin/CSP、过期与真实 HTTP 等验收仍需在启动前核对，不把准备资源视为应用可用。

用户授权直接执行并要求完整脚本。本步新增 prepare:bundled，统一项目路径解析、
JDK 21 校验、Maven package、可执行 JAR 检查、jlink、Runtime 验证和现有资源预检。
通过 --jdk-home 或当前 JAVA_HOME 指定 JDK，仅子进程环境生效，不处理全局 Maven。
准备清单记录后端哈希和 Runtime 指纹，匹配 Runtime 可复用；未知或被改动的旧
资源拒绝覆盖，受管理资源更新先备份并在失败时回滚，不清理业务数据。排他锁阻止
并发准备，临时与历史资源留在被忽略的 bundle-input 内且不进入打包资源映射。
先补脚本和故障测试，再实际执行准备；不将资源准备等同窗口、认证或完整安装验收。

脚本已落地并实际连续执行两次，均成功：首次生成 JAR 与 Java 21.0.4 运行镜像，
第二次复用 Runtime，旧 JAR/清单备份至 .history。两次 Maven package Reactor
均通过，Bootstrap 154 项零失败；执行现有资源预检通过，Git 忽略检查通过。
新增九项脚本专项全部通过，含真实目录链接拒绝和提升失败回滚，npm test 共
四十六项全部通过。脚本未启动业务后端、窗口或安装器；准备只改变被忽略的构建
资源与相关脚本/文档，用户原有暂存删除记录保留。运行镜像实际 JNA/SQLite/SSH、
WebView Origin/CSP 和 HTTP 联调仍未验收。

用户授权实现便携 ZIP。新增 portable:bundled / portable:client，复用受控 Tauri
构建并传 --no-bundle，默认 release，可显式 --debug 生成标识清楚的开发 ZIP。
首期 Windows 原生构建，不交叉编译；按白名单从本次构建 EXE 及准备资源整理目录，
一体包带 backend/runtime，纯客户端不携带它们。ZIP 包含说明与 SHA-256 文件清单，
压缩后逐项核验路径、数量、大小与哈希，不包含数据库、凭据、历史和缓存。
不覆盖旧 ZIP，每次独立 staging 与输出；不自动运行可执行文件。数据仍在系统
应用目录，便携指解压运行，不等于随 U 盘迁移数据或免 WebView2。
Windows x64 两种 Release ZIP 已实际生成：client 为 1,908,237 字节、4 个文件，
bundled 为 76,440,973 字节、186 个文件；逐文件与整包 SHA-256 验证通过。
一体版整理后的 Runtime 执行 java -version 返回 21.0.4，不启动业务后端。
便携八项专项及 npm test 共五十四项通过，package:check、package:verify 十二项
及两种 Cargo feature 检查通过；测试覆盖两种真实 ZIP、中文文件名、同大小篡改、
未声明文件、目录链接和数据库污染拒绝。失败调试产物保留并标记 .failed，
正式包只在核验后从 .partial 提升。规划、ADR 与打包说明同步；真实认证与窗口
联合验收、无 JDK 环境及 JNA/SQLite/SSH 完整运行验收保持独立。

用户已在 local-windows 白名单加入 http://tauri.localhost。新增三项行为测试直接
读取实际 YAML，通过受控模拟输入帧创建真实会话，验证打包来源预检、合法认证、
缺失/错误令牌拒绝，以及相似域名、错误协议/端口、null 和尾斜线来源拒绝。
相关二十六项专项通过；mvn -pl linkssh-bootstrap -am test 通过，Bootstrap
157 项零失败，含既有架构检查。未更改生产 API 可见性或访问个人数据。

下一手写块仅在 tauri.bundled.conf.json 声明一体包 CSP：资源来自应用自身，
脚本不允许 unsafe-inline/unsafe-eval，React 动态样式仅通过 style-src-attr 放行；
网络连接只允许 Tauri IPC 与 http://127.0.0.1:*，端口由原生 Endpoint/认证继续绑定。
不把此环回策略写入共享配置或纯客户端，不为远程配置开放所有 http/https 地址。
纯客户端 CSP 独立处理，当前块待用户手写和构建核验；不宣称真实 WebView 已验证。
已有 ZIP 不会随源码配置更新；来源与 CSP 完成后重新准备后端并生成一体便携包。

一体版 CSP 已由用户手写完成。npm test 五十四项、package:check、package:verify
十二项及两种 Cargo feature 检查通过。受控命令 package:bundled -- --debug
--no-bundle --ci 实际构建成功，生成 bundled/debug/linkssh-desktop.exe，确认
覆盖配置能被 Tauri 构建接受；保留既有未使用方法和链接器提示，不宣称为运行失败。
未启动窗口或业务后端，不能将配置/编译检查当作 WebView CSP 拦截实测。
下一教程块由用户先 prepare:bundled，再 portable:bundled，生成同时包含最新
Origin 后端与 CSP 前端的一体版 Release ZIP。旧包保留，当前未刷新 ZIP。
纯客户端 CSP、真实窗口/HTTP 与退出回收继续独立验收，不提前开放凭据入口。

再次核验便携产物：最新 a5bb88b3-216c-4aab-9533-4891729fcff1.zip 整包哈希通过，
但内嵌 JAR 的 application-local-windows.yml 仍只有两个开发 Origin，缺少
http://tauri.localhost；后端哈希与旧准备清单一致。该 ZIP 还早于 CSP 配置修改。
因此资源更新步骤尚未完成，维持当前教程块，先 prepare:bundled 再 portable:bundled，
待重新检查包内实际配置后才能进入窗口验收，不以 ZIP 文件存在判定完成。

用户已完成资源更新与一体版 Release 重新打包。最新
1c1cc0f5-2c3b-47a1-8ede-232df265f4b3.zip 为 76,442,827 字节，包含 186 个条目。
整包及清单内 185 个文件的 SHA-256、路径和大小逐项核验通过；EXE 与 JAR 哈希
匹配当前构建及准备资源。直接读取包内 JAR，确认 local-windows 已包含
http://tauri.localhost，新 EXE 与旧包不同且构建晚于 CSP 配置修改。
更新产物步骤完成，下一教程块由用户解压到独立目录，首次启动真实窗口并刷新
主机列表，确认页面、IPC、受保护 HTTP 与空列表语义；再观察关闭窗口后的所属
Java 进程回收。仅验收查询，不录入凭据。当前仍未执行真实窗口验收；已有 stop
使用 kill/wait 兜底，进程被回收不能等同于已实现优雅关闭协议。

用户反馈新版窗口及主机列表刷新“可以了”，记录为人工功能验收通过；助手未直接
操作窗口或检查浏览器网络事件，不扩大为 CSP 攻击拦截验证。随后只读查询当前
进程，未发现 LinkSSH 桌面进程及便携输出目录下的 Java 进程。因未采集关闭前的
所属进程 PID，退出回收仍待一次启动前后关联核验，不仅凭当前无进程判定完成。
下一步由用户启动现有 smoke 目录中的 EXE，记录其直接 Java 子进程与监听地址，
正常关闭窗口后确认原 PID 和端口退出；不终止其他进程。

用户授权助手直接执行退出验收。使用已解压的新一体便携包启动独立实例，桌面
PID 66816、直接 Java 子进程 PID 42288，检测到主窗口及唯一监听
127.0.0.1:60733，无通配或外网地址。通过 CloseMainWindow 请求正常关闭桌面，
十秒内桌面退出，所属 Java 进程及监听端口均消失；按 PID 与创建时间关联核验，
未终止其他进程。生命周期报告保存在忽略的 smoke 目录，文件名为
lifecycle-ab70e6a718134f1988305694c64ff153.json。进程与端口回收验收通过。
本次不修改业务代码，不重跑编译测试，也不扩大为 Java 优雅关闭协议验收；
现有 Drop 仍通过 kill/wait 回收。用户先前已确认页面及列表刷新可用，本次仅
验证窗口存在、父子关系、环回监听和关闭回收。纯客户端 CSP、会话过期/轮换及
敏感入口相关验收仍待完成。

下一教程块收尾一体包 Java 优雅关闭，分为读取器、Java 生命周期装配、Rust 管道
持有与有界等待三个可验证块，不引入公开 HTTP 关闭端点。沿用受控 stdin，启动
LSAS 帧后保留写端，正常退出发送五字节 [4B LSSD][1B version=1] 并关闭写端；
Java 在就绪后等待关闭帧，完整合法帧或帧开始前 EOF 均触发 Spring 上下文关闭。
EOF 表达父进程通道断开；截断/非法帧作为协议故障保留原始异常并失败关闭，不
扫描或跳过未知字节。原生等待设有界限，超时再强杀回收，纯客户端不编译此链路。
首块仅新增 LinkSshLocalApiShutdownInput 读取器，由用户手写；不自行创建线程或
关闭传入流，不改变启动帧或会话协议。当前 Rust 启动后立即关 stdin，必须待
后续父子两端同时调整后才能启用监听，不能单独接入而导致启动即关闭。
本轮只更新规划与 ADR，不修改生产代码；读取器测试待用户完成后补齐。

关闭指令读取器已由用户完成，新增七项专项全部通过，覆盖完整与分段帧、帧后
数据保留、干净 EOF、全部截断位置、标识/版本拒绝、禁止重新同步及原始 I/O
异常传播；不读取真实 stdin。mvn -pl linkssh-bootstrap -am test 通过，Bootstrap
164 项零失败，其他受影响模块成功。保留用户生产代码和暂存状态。
下一手写块为 session 包内 LinkSshLocalApiShutdownListener，接收所属上下文与
输入流，所属 ApplicationReadyEvent 只启动一次虚拟读取线程；合法指令、父断开
或 I/O 故障都交由独立非守护平台线程调用上下文 close，避免清理只依赖守护线程。
正常记录原因，故障保留异常栈；上下文已关闭时不重复请求关闭。不自行关闭输入
流或读取初始化帧。暂不添加 Component、Bean 或其他注册，待 Rust 保留 stdin
并具备有界关闭后一起启用。监听器生产代码待用户手写，未实测或启用优雅退出。

关闭监听器已由用户完成，沿用用户新增的 provided Lombok 依赖与 Slf4j 注解。
新增十项监听器测试通过，连同读取器共十七项通过：验证所属/非活跃上下文、
并发事件只启动一次、非守护平台关闭线程、EOF、协议与 I/O 失败关闭及原始栈、
已关闭上下文不重复关闭、关闭自身失败诊断及真实 Spring Bean 销毁。测试通过
门闩等待 close 完成，不把 Bean 销毁回调开始误当作上下文已经关闭。
mvn -pl linkssh-bootstrap -am test 通过，Bootstrap 174 项零失败，其他受影响
模块成功；未启动真实后端或修改用户生产代码。
下一手写块只调整 local_backend_process.rs：使用 Child.stdin.as_mut 发送启动帧，
保留 Child 原有 stdin 所有权；新增显式 shutdown，take 写端发送 LSSD/version，
关闭写端并最多等待十秒，超时强杀。写入失败保留原错误并尝试回收；stop 与 Drop
继续用于强制兜底。不增加重复管道字段或新的进程接口，不改变纯客户端编译边界。
Java 监听器仍不注册，Tauri 正常退出调用点留待两端准备完成后一起启用。既有
Java 进程 fixture 仍要求启动后 EOF，待用户完成本块后直接调整为新协议，不维护
旧协议分支；当前尚未运行新 Rust 关闭链路。

Rust 已由用户保留 stdin 并新增 shutdown。助手将 Java 进程 fixture 改为启动
不等待 EOF、关闭时读取 LSSD/version 并确认写端 EOF，正常路径写关闭记录、
释放 FileLock 后以 0 退出。新增五项关闭专项全部通过，覆盖精确帧/EOF、正常
退出、十秒超时回收、已退出状态保留、双实例隔离及管道写入失败后回收。
完整 local_backend_process_test 二十项全部通过，含真实三十秒启动超时；两种
Cargo feature 检查通过。测试只运行专用 Java fixture，不启动 Spring 后端或
访问个人存储。
下一手写块在 local-windows 注册现有关闭监听器：Component/Profile，加生产
构造器依赖已初始化会话和具名受控输入，保留包内双参数构造器供隔离测试。
现在 Rust 已保留管道，可以启用 Java 监听；Tauri 显式 shutdown 调用点仍待
下一块接入并联合验证，不把 fixture 成功等同真实 Spring 优雅退出完成。

用户已注册 local-windows 关闭监听器，生产构造器依赖已初始化会话和具名输入。
新增四项装配测试通过，覆盖 Profile 排除、多个 InputStream 下的 Qualifier 绑定、
初始化帧先于关闭帧读取、初始化失败终止注册及缺失会话拒绝。测试使用隔离输入，
真实 Spring 容器发布就绪事件后能读取关闭帧并关闭自身；不读取 System.in。
监听器、读取器和会话装配相关二十七项专项全部通过。
mvn -pl linkssh-bootstrap -am test 通过，Bootstrap 178 项零失败，其他受影响
模块回归成功，未修改生产代码或启动真实桌面/业务后端。
下一手写块仅接 Tauri RunEvent::Exit：先从 Mutex 取出进程所有者并释放锁，再
调用 shutdown；异常记录安全诊断，随后所有者 Drop 继续强制兜底。避免持锁等待
Java 退出，不添加前端可调用的关闭命令，纯客户端继续条件编译排除。此调用点
待用户手写，实际一体包尚未按新协议重建并验收。

用户已在 RunEvent::Exit 接入显式 shutdown，源码核对确认先 take 所有者并释放
Mutex，再等待 Java 退出；错误有诊断，Drop 强制回收保留。两种 Cargo feature
检查通过，五项原生关闭专项再次通过；既有未使用诊断方法提示保留。
核验当前 bundle-input 中 JAR 尚无 LinkSshLocalApiShutdownListener.class，最新
一体 ZIP 仍为 1c1cc0f5-2c3b-47a1-8ede-232df265f4b3，因此真实优雅退出不能沿用
旧包验收结果。下一步由用户依次 prepare:bundled、portable:bundled，完成后检查
新包中的监听器及当前 EXE/JAR，再验收真实 Spring 关闭日志、退出状态、进程/
监听清理与资源释放。不仅凭进程消失宣称优雅退出；本轮未重建制品或启动窗口。

新版一体包已由用户生成：28059acd-db1e-417a-bd7e-c68074cb1d66.zip，Release，
78,332,879 字节，186 条目。整包和清单内 185 个文件的路径/大小/SHA-256 全部
核验通过，内嵌 JAR 包含关闭监听器，EXE/JAR 与当前构建一致。检查时未发现
运行中的桌面实例。下一小步由用户解压新包，重定向 stderr 并正常关闭窗口，
采集 reason=REQUESTED、资源关闭完成及无超时/关闭失败诊断。当前仅产物核验
通过，尚未执行新版真实窗口优雅退出，不把旧包的进程回收结果替代此验收。

用户授权助手执行新版真实优雅退出验收。解压 28059acd 一体 ZIP 至独立 graceful
目录，启动桌面 PID 42308 与唯一 Java 子进程 PID 41392，监听仅为
127.0.0.1:64990。通过 CloseMainWindow 正常关闭，约 147 毫秒后两进程均以 0
退出，所属 Java 及监听清除。日志确认 reason=REQUESTED、Graceful shutdown
complete，无关闭失败、上下文关闭失败或超时强杀诊断。退出后 SQLite 文件可
独占打开，凭据目录 .writer.lock 可重新取得字节范围锁，随即释放；未读取或写入
存储正文，不修改业务代码或终止其他实例。验收报告位于忽略的 graceful 目录：
graceful-cb6d3a7775f04880bd293ec379d95258/lifecycle-result.json。
纠正先前验收口径：项目使用 SQLiteDataSource，没有 Hikari 连接池，不能要求
Hikari 的 Shutdown completed 日志。首次脚本因此误判失败；报告保留原字段并
标明该项不适用，改以实际文件句柄/目录锁释放及正常退出证据判定，通过。
本项为无活动 SSH 任务时的正常关窗验收，不覆盖长任务排空、强制崩溃、会话
轮换、纯客户端 CSP 或敏感入口完整验收。

## 14. 变更记录

| 日期       | 版本  | 变更                                                                                                                                                                                                                                                                                                                                                                 |
|------------|-------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 2026-12-14 | 2.190 | 用户授权执行当前桥接块，落地四个受控 Tauri 命令、有界连接登记、共享任务结果和窗口退出接线；生产与 MockRuntime 共用注册表。两种 feature 各十五项检查、locked/offline check 及调试应用链接通过，交付配置与十二项守卫检查通过。补齐 Windows Common Controls v6 清单修复测试程序加载；前端、真实窗口和联合停机预算仍待验收，未构建发布包。                               |
| 2026-12-14 | 2.189 | 用户已写入单连接循环，实际双 feature 编译通过。推进受控 IPC 与原生任务所有者教程；仓库外实际 Tauri 双 feature 编译和九项检查通过，覆盖握手占额/取消、真实字节、并发关闭、旧标识隔离及共享诊断。项目业务未由助手修改，WebView、xterm.js 和联合停机预算仍待验收。                                                                                                      |
| 2026-12-14 | 2.188 | 原生认证接线已由用户写入并通过实际双 feature 编译，推进单条原生连接与有界 IPC 教程。仓库外实际 Tauri 双 feature 编译与十项检查通过（含 WS 回环），覆盖独立消费窗口、发送/控制队列限额和实际退出。项目业务与 Cargo 未由助手修改，命令、WebView、Java 联调和页面仍待装配。                                                                                             |
| 2026-12-14 | 2.187 | 实际原生握手双 feature locked/offline 编译通过，恢复认证接线教程。复用现有类型准备消费式敏感请求头转换、统一认证读取与可信窗口握手；仓库外实际 Tauri 参考编译及 3+2 项检查通过。项目业务未由助手修改，不注册原始 socket IPC，真实窗口、有界桥接与页面仍待实现。                                                                                                      |
| 2026-12-14 | 2.186 | 原生握手源码、Endpoint、依赖与模块声明已由用户写入；实际 Cargo 验证遇到缓存锁竞争与不可达本机代理，未完成依赖解析及双 feature 编译。本轮等待任务已停止，不修改业务或全局代理，不终止 IDE 任务，停留当前步骤完成验证后再接 IPC。                                                                                                                                      |
| 2026-12-14 | 2.185 | 终端 HTTP API 手写及前端构建通过，推进 Endpoint 与原生 WS 握手教程，依赖选型写入 ADR-0018。隔离 Rust 参考两种 feature 组合各六项检查通过；未修改业务或 Cargo，未注册 IPC，实际 Tauri、WSS 与平台联调待验证。                                                                                                                                                         |
| 2026-12-14 | 2.184 | 后端收敛已提交，恢复桌面终端教程，准备打开/关闭 HTTP API 的完整手写代码，复用现有请求层。虚拟 TypeScript 项目编译及实际请求层合成响应检查通过；业务源码未写入，不新增依赖，原生 WS 与 xterm.js 待接线。                                                                                                                                                              |
| 2026-12-14 | 2.183 | 按授权落地后端 WebSocket 读写与生命周期收敛，移除 CleanupCoordinator/StreamState 及重复任务包装，同步 HTTP、握手、配置和正式行为测试。实际本地过滤器与 Tomcat→MINA→SSH 合成回显通过，含 401/403、字节、ACK、resize 和关闭。全量 clean verify 1275 项通过、3 项平台跳过，15 项 ArchUnit、2 项 Modulith 与十份消费 POM 检查通过；Tauri/xterm.js 和真实主机验收待完成。 |
| 2026-12-14 | 2.182 | 准备完整后端闭环的十一份教程参考，减少重复所有者、策略包装与清理登记，同时接实际读写、READY/ACK、resize 与关闭。Java 21 内存编译、运行层检查及真实 WebSocket→MINA 通道→SSH 合成回显回环通过；不等同真实命令、生产认证或桌面端验收。业务源码未修改，正式测试迁移及启用验收待完成。                                                                                    |
| 2026-12-14 | 2.181 | 按用户纠正保留首版 WebSocket，撤回未经要求的长轮询替代方案。ADR-0018 改为职责收敛，保留现有协议、ACK、心跳和原生桥接，减少重复状态、任务包装及清理登记；同步全部相关文档和本地约束，未修改生产代码。                                                                                                                                                                 |
| 2026-12-14 | 2.180 | 压缩规划首页并增加以完整交互交付为目标的约束；本轮曾误将简化解释为采用长轮询，已由 2.181 撤回，不能作为当前传输选型依据。源码未按错误方案修改。                                                                                                                                                                                                                      |
| 2026-12-14 | 2.179 | 按用户复杂度反馈暂停上一条 ACK 教程，转为评估终端传输层收敛与最小可用交互闭环。本轮仅只读核查和更新规划，不修改或删除业务代码，不将简化建议视为已采纳的架构决策。                                                                                                                                                                                                    |
| 2026-12-14 | 2.178 | 恢复教程，推进现有 Connection 的单块输出 ACK 窗口、固定期限与关闭唤醒，区分预期取消和任务故障。完整单文件参考通过 Java 21 内存编译、12 组隔离检查及隔离环境中的 181 项既有回归；生产手写和正式回归待完成，不启用实际读写、READY 或路由。                                                                                                                             |
| 2026-12-14 | 2.177 | 按明确授权落地逐流任务归属与实际退出确认，同步共享故障合并、脱敏诊断和周期回收。新增任务归属 17 项、实际生命周期 5 项及诊断 4 项；相关回归 196 项及全量 1465 项通过，零失败和错误、3 项平台条件跳过，架构与消费 POM 检查通过。未启用 READY、实际读写循环、路由或自动扫描，后续恢复教程。                                                                             |
| 2026-12-14 | 2.176 | 推进逐流任务登记、启动和退出确认教程，复用 Connection、FutureTask 与现有清理；合并规则收拢到流服务。六份完整参考通过 Java 21 内存编译、12 组隔离检查及隔离环境的 170 项既有回归；生产手写和正式回归待完成，不启用 READY、数据路由或自动扫描。                                                                                                                        |
| 2026-12-14 | 2.175 | 独立读写执行器手写已核验，扩展容量、双向隔离、取消及销毁测试，新增实际生命周期在读写满额时仍回收 Shell 的回归；专项 44 项及全量 1437 项通过，零失败和错误、3 项平台条件跳过，架构与消费 POM 检查通过。仅补测试和文档，实际传输任务登记及退出确认留在下一教程块。                                                                                                     |
| 2026-12-14 | 2.174 | Handler 两处修正已写入，14 项 Handler 回归、关联 95 项及全量 1430 项通过，零失败和错误、3 项平台条件跳过。测试的 6 处清理执行器查询显式命名；继续独立读写执行器教程，完整参考通过 Java 21 内存编译及 7 组隔离检查，生产手写待完成，不启动传输或开放路由。                                                                                                            |
| 2026-12-14 | 2.173 | Handler 手写生产编译通过；新增两项正式回归，均复现子协议大小写匹配与分片声明的偏差。提供两个方法的精确修正，业务代码由用户修改；停留本步，不推进 READY、路由或自动扫描，不重跑全量。                                                                                                                                                                                 |
| 2026-12-14 | 2.172 | 推进 Handler 的建立、拒绝及关闭回调教程，复用流服务和既有诊断。完整参考通过 Java 21 内存编译及 14 组隔离检查；生产手写和正式回归待完成，不新增管理器或依赖，不注册路由、不启用自动扫描，不发送 READY。                                                                                                                                                               |
| 2026-12-14 | 2.171 | 断开连接周期清理手写已核验，新增 8 项正式回归；专项 104 项及全量 1416 项通过，零失败和错误、3 项平台条件跳过，含十五项 ArchUnit 与两项 Modulith。十份消费 POM 无未解析 revision；未修改业务实现，不启用自动启动，不注册路由。                                                                                                                                        |
| 2026-12-14 | 2.170 | 连接归属已提交，恢复教程模式，推进断开数据连接后的周期清理，复用现有状态、调度和有界清理组件。三份完整参考编译及 9 项行为检查通过，生产手写及正式回归待完成；不启用自动启动，不注册路由。                                                                                                                                                                            |
| 2026-12-14 | 2.169 | 按明确授权补齐真实连接保存与关闭回调，迁移六份测试的 48 处调用；既有相关 154 项及新增 18 项连接归属回归通过。生产编译及全量 1406 项通过，零失败和错误、3 项平台跳过，十份消费 POM 无未解析 revision；未推进 Handler 或路由。                                                                                                                                         |
| 2026-12-14 | 2.168 | 核验当前连接归属手写，主体配套已存在；流对象缺少关闭回调方法导致生产编译失败，激活时还漏掉保存连接。按用户反馈改为只讲当前文件两处精确修改，不自动改业务代码，不推进后续或迁移测试。                                                                                                                                                                                 |
| 2026-12-14 | 2.167 | 握手已提交，恢复教程模式，推进真实 WebSocket 归属及关闭回调确认，复用现有流与清理组件。三份完整参考编译及 12 项行为检查通过；生产手写和正式测试迁移待完成，不新增管理组件或依赖，不注册路由。                                                                                                                                                                        |
| 2026-12-14 | 2.166 | 按授权修复握手编译、候选属性及缺失资源，正式回归复现并修正升级失败漏撤销。新增 30 项握手回归，含实际 Spring 升级拒绝与认证过滤器；专项 44 项和全量 1388 项通过，零失败和错误、3 项平台跳过。未接入 Handler、实际网络路由或自动扫描。                                                                                                                                 |
| 2026-12-14 | 2.165 | 握手手写核验未通过：缺少错误定义及未定义 cleanup 导致编译失败，请求属性误存 Optional 导致失败回退缺失，三份语言资源尚未补齐。停留当前步骤提供修正，未修改业务代码或运行正式测试，不进入后续接线。                                                                                                                                                                    |
| 2026-12-14 | 2.164 | 共享可信 Principal 适配已写入，新增 3 项正式回归；专项 72 项和全量 1358 项通过，零失败和错误、3 项平台跳过。推进握手拦截器教程，四份 Java 参考编译及 21 项行为检查通过，含实际 Spring 升级拒绝回退及装配；生产手写和语言资源待完成。                                                                                                                                 |
| 2026-12-14 | 2.163 | 流服务绑定及身份复核已写入，新增 8 项回归并扩展 Spring 装配测试；专项 58 项及全量 1355 项通过，零失败和错误、3 项平台跳过。推进本地可信 Principal 适配复用教程，两份参考编译及 10 项行为检查通过，生产手写待完成。                                                                                                                                                   |
| 2026-12-14 | 2.162 | 原子绑定已写入，新增 21 项状态、并发和真实 Spring 装配回归；专项 95 项及全量 1347 项通过，零失败和错误、3 项平台跳过。推进现有流服务绑定入口与身份复核教程，完整参考编译及 6 项行为检查通过，服务层生产手写待完成。                                                                                                                                                  |
| 2026-12-14 | 2.161 | HTTP 失败映射已提交，恢复教程模式，推进现有流对象和注册表的原子绑定。完整参考通过 Java 21 内存编译及 14 项行为检查；生产手写和正式回归待完成，不新增管理组件、依赖或 WebSocket 路由。                                                                                                                                                                                |
| 2026-12-14 | 2.160 | 按授权补齐终端 HTTP I/O 失败映射及三份语言资源；实际 MVC 复现并修正 cause 匹配遗漏外层清理异常的问题，中断保持传播。新增和扩展 8 项接口回归，专项 64 项及全量 1326 项通过，零失败和错误、3 项平台跳过；十份消费 POM 无未解析 revision。                                                                                                                              |
| 2026-12-14 | 2.159 | ADR-0017 收敛已提交，恢复教程模式，推进终端 HTTP 已知 I/O 技术失败的受限映射；复用现有诊断和国际化，参考代码通过 Java 21 内存编译。生产手写、语言资源及实际 MVC 回归待完成，HTTP/WS 与页面交互尚未接线。                                                                                                                                                             |
| 2026-12-14 | 2.158 | 按 ADR-0017 将六个清理/检查组件收拢为协调器和生命周期，复用 JDK FutureTask 与现有 Spring 资源；迁移行为测试、更新复用约束，专项 95 项和全量 1318 项通过，零失败和错误、3 项平台跳过。自动启动保持关闭，HTTP/WS 接线及联合停机验收待后续推进。                                                                                                                        |
| 2026-12-14 | 2.157 | 共享停机预算已写入，新增和扩展 5 项正式验证，相关专项 85 项通过；Java 21 全量 clean verify 共 1400 项、零失败和错误、3 项跳过。继续复用检查组件触发停机清理教程。                                                                                                                                                                                                    |
| 2026-12-14 | 2.156 | 检查故障诊断重载已写入，新增 9 项正式测试，相关专项 112 项通过；Java 21 全量 clean verify 共 1395 项、零失败和错误、3 项跳过。继续共享停机等待预算教程。                                                                                                                                                                                                             |
| 2026-12-14 | 2.155 | 共享检查 Bean 已写入，新增 3 项装配测试并补齐原有测试依赖，相关专项 98 项通过；Java 21 全量 clean verify 共 1386 项、零失败和错误、3 项跳过。继续检查故障诊断教程。                                                                                                                                                                                                  |
| 2026-12-14 | 2.154 | 单轮检查已写入，新增 18 项正式测试，相关专项 103 项通过；Java 21 全量 clean verify 共 1383 项、零失败和错误、3 项跳过。继续检查组件的共享装配教程。                                                                                                                                                                                                                  |
| 2026-12-14 | 2.153 | 共享提交 Bean 已写入，新增 2 项装配测试并扩展多执行器覆盖，相关专项 92 项通过；Java 21 全量 clean verify 共 1365 项、零失败和错误、3 项跳过。继续单轮结果收集与绑定超时检查教程。                                                                                                                                                                                    |
| 2026-12-14 | 2.152 | 统一清理提交入口已写入，新增 18 项测试，相关专项 90 项通过；Java 21 全量 clean verify 共 1363 项、零失败和错误、3 项跳过。继续统一提交入口的共享装配教程。                                                                                                                                                                                                           |
| 2026-12-14 | 2.151 | 共享结果 Bean 已写入，新增 3 项装配测试，相关专项 72 项通过；Java 21 全量 clean verify 共 1345 项、零失败和错误、3 项跳过。继续结果预留、任务提交及句柄交接的统一入口教程。                                                                                                                                                                                          |
| 2026-12-14 | 2.150 | 有界结果保存已写入，新增 15 项测试，相关专项 69 项通过；Java 21 全量 clean verify 共 1342 项、零失败和错误、3 项跳过。继续结果组件的共享装配教程。                                                                                                                                                                                                                   |
| 2026-12-14 | 2.149 | 清理结果观察已写入，新增 12 项测试，相关专项 67 项通过；Java 21 全量 clean verify 共 1327 项、零失败和错误、3 项跳过。继续有界结果保存与单次消费教程。                                                                                                                                                                                                               |
| 2026-12-14 | 2.148 | 终端清理诊断已写入，新增 11 项测试，相关专项 79 项通过；Java 21 全量 clean verify 共 1315 项、零失败和错误、3 项跳过。继续清理结果的单次观察与安全结果缓存教程。                                                                                                                                                                                                     |
| 2026-12-14 | 2.147 | 共用脱敏栈及 HTTP 迁移已写入，新增和扩展 17 项测试，相关专项 68 项通过；Java 21 全量 clean verify 共 1304 项、零失败和错误、3 项跳过。继续终端清理最终诊断教程。                                                                                                                                                                                                     |
| 2026-12-14 | 2.146 | 共享清理装配已写入，新增 2 项装配测试，相关专项 56 项通过；Java 21 全量 clean verify 共 1287 项、零失败和错误、3 项跳过。继续提取 HTTP 与终端共用的脱敏栈格式化能力。                                                                                                                                                                                                |
| 2026-12-14 | 2.145 | 清理提交组件已写入，新增 13 项测试，相关专项 64 项通过；Java 21 全量 clean verify 共 1285 项、零失败和错误、3 项跳过。继续清理任务登记与提交组件的共享装配教程。                                                                                                                                                                                                     |
| 2026-12-14 | 2.144 | 清理任务登记已写入，新增 14 项测试，相关专项 51 项通过；Java 21 全量 clean verify 共 1272 项、零失败和错误、3 项跳过。继续异步清理提交与只读结果观察教程。                                                                                                                                                                                                           |
| 2026-12-14 | 2.143 | Spring 任务装配已写入，新增 10 项容器测试，相关专项 46 项通过；Java 21 全量 clean verify 共 1258 项、零失败和错误、3 项跳过。继续清理任务登记与去重教程。                                                                                                                                                                                                            |
| 2026-12-14 | 2.142 | 内部关闭入口及共用预算已写入，新增 10 项测试，相关专项 139 项通过；Java 21 全量 clean verify 共 1248 项、零失败和错误、3 项跳过。继续 Spring 调度及有界清理任务装配教程。                                                                                                                                                                                            |
| 2026-12-14 | 2.141 | 注册表超时候选查询已写入，新增 9 项测试，相关专项 129 项通过；Java 21 全量 clean verify 共 1238 项、零失败和错误、3 项跳过。继续统一显式及内部关闭入口教程。                                                                                                                                                                                                         |
| 2026-12-14 | 2.140 | 流时长配置及启动校验已写入，新增 16 项测试，相关专项 59 项通过；Java 21 全量 clean verify 共 1229 项、零失败和错误、3 项跳过。继续注册表超时候选快照教程。                                                                                                                                                                                                           |
| 2026-12-14 | 2.139 | 共享流装配已写入，新增 9 项真实容器测试，相关专项 136 项通过；Java 21 全量 clean verify 共 1213 项、零失败和错误、3 项跳过。继续绑定预算和检查周期的强类型配置教程。                                                                                                                                                                                                 |
| 2026-12-14 | 2.138 | 协议配置已写入，新增 7 项 Boot 装配测试，相关专项 100 项通过；Java 21 全量 clean verify 共 1204 项、零失败和错误、3 项跳过。继续共享流注册表及流服务装配教程。                                                                                                                                                                                                       |
| 2026-12-14 | 2.137 | ERROR 契约与编码新增 9 项测试，协议专项 125 项通过。Java 21 全量 clean verify 共 1197 项，零失败和错误、3 项跳过。继续协议 Codec 的 Spring 装配教程。                                                                                                                                                                                                                |
| 2026-12-14 | 2.136 | 收发共用文本校验与服务端 JSON 编码新增 22 项测试，协议专项 116 项通过。Java 21 全量 clean verify 共 1188 项，零失败和错误、3 项跳过。继续 ERROR 契约与编码教程。                                                                                                                                                                                                     |
| 2026-12-14 | 2.135 | 服务端正常控制事件新增 13 项正式测试。Java 21 全量 clean verify 共 1166 项，零失败和错误、3 项跳过。继续服务端 JSON 编码与收发文本约束复用教程。                                                                                                                                                                                                                     |
| 2026-12-14 | 2.134 | UUID 共享、调用者解析及客户端 JSON Codec 新增 77 项测试，相关 HTTP 回归共 183 项通过。Java 21 全量 clean verify 共 1153 项，零失败和错误、3 项跳过。继续服务端正常控制消息类型教程。                                                                                                                                                                                 |
| 2026-12-14 | 2.133 | 确定 Interfaces 内部 UUID 解析共享及注入 JsonMapper 派生只读 ObjectReader 的方案。Interfaces 编译通过，三个参考文件通过 80 项临时检查，生产收拢待教程写入。                                                                                                                                                                                                          |
| 2026-12-14 | 2.132 | 客户端控制消息新增 8 项测试，终端流与协议专项 136 项通过。Java 21 全量 clean verify 共 1076 项，零失败和错误、3 项跳过。继续严格 JSON Codec 教程。                                                                                                                                                                                                                   |
| 2026-12-14 | 2.131 | 二进制 Codec 25 项测试通过，终端流与协议专项 128 项通过。Java 21 全量 clean verify 共 1068 项，零失败和错误、3 项跳过。继续客户端控制消息类型教程。                                                                                                                                                                                                                  |
| 2026-12-14 | 2.130 | 完成终端流打开、结果发布与失败补偿，新增 29 项打开测试，流专项 103 项通过。Java 21 全量 clean verify 共 1043 项，零失败和错误、3 项跳过；HTTP/WS 尚未接线。                                                                                                                                                                                                          |
| 2026-12-14 | 2.129 | 待绑定终端流显式关闭新增 9 项服务测试，流专项 74 项通过。Java 21 全量 clean verify 共 1014 项，零失败和错误，3 项跳过。                                                                                                                                                                                                                                              |
| 2026-12-14 | 2.128 | 终端流注册表补偿新增 6 项测试，覆盖原始预留、客户端隔离、标识冲突、停机重试和发布竞争。Java 21 全量 clean verify 共 1005 项，零失败和错误，3 项跳过。                                                                                                                                                                                                                |
| 2026-12-14 | 2.127 | 未发布终端的单流补偿新增 7 项测试，覆盖打开结果校验、重复回调、正常发布隔离、关闭来源限制与停机重试。Java 21 全量 clean verify 共 999 项，零失败和错误，3 项跳过。                                                                                                                                                                                                   |
| 2026-12-14 | 2.126 | 待绑定流受控清理重试新增 6 项测试，覆盖失败通知前后、重试资格、多轮故障隔离、额度保留及并发执行权。Java 21 全量 clean verify 共 992 项，零失败和错误，3 项跳过。                                                                                                                                                                                                     |
| 2026-12-14 | 2.125 | 注册表关闭结果提交新增 5 项测试，覆盖执行权、终端标识复用、失败保留、并发结果和停机唤醒。Java 21 全量 clean verify 共 986 项，零失败和错误，3 项跳过。                                                                                                                                                                                                               |
| 2026-12-14 | 2.124 | 单流关闭结果转换新增 5 项测试，覆盖无效参数、跨终端隔离、迟到回调、故障保留和延后通知。Java 21 全量 clean verify 共 981 项，零失败和错误，3 项跳过。                                                                                                                                                                                                                 |
| 2026-12-14 | 2.123 | 注册表统一处理待绑定流的关闭请求，新增 6 项测试，覆盖归属、超时、停机、并发执行权及独立终端。Java 21 全量 clean verify 共 976 项，零失败和错误，3 项跳过。                                                                                                                                                                                                           |
| 2026-12-14 | 2.122 | 待绑定流关闭执行权与共享结果新增 7 项测试。Java 21 全量 clean verify 共 970 项，零失败和错误，3 项跳过。下一步接入注册表。                                                                                                                                                                                                                                           |
| 2026-12-14 | 2.121 | 修复 Execution 停机后候选通道关闭失败时丢失句柄的问题。新增 6 项回归，全量 clean verify 共 963 项，零失败和错误，3 项跳过。                                                                                                                                                                                                                                          |
| 2026-12-14 | 2.120 | 细化 ADR-0016 的资源交接与分层关闭条件。151 项既有专项通过，另行复现停机拒绝登记后候选通道补偿失败的回收缺口，待修复。                                                                                                                                                                                                                                               |
| 2026-12-14 | 2.119 | 双索引发布、归属与停机竞争新增 7 项测试。Java 21 全量 clean verify 共 957 项，零失败和错误，3 项跳过。下一步协调并发关闭。                                                                                                                                                                                                                                           |
| 2026-12-14 | 2.118 | 单流打开与绑定期限新增 9 项测试。Java 21 全量 clean verify 共 950 项，零失败和错误，3 项跳过。下一步登记双索引。                                                                                                                                                                                                                                                     |
| 2026-12-14 | 2.117 | 流注册表预留与停止协调通过 7 项专项验证。全量 941 项，零失败和错误，3 项跳过。推进待绑定状态与期限。                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.116 | 终端流状态枚举与 Java 21 编译核验通过，推进打开预留、迟到回调隔离与停止等待教程；注册表尚未写入                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.115 | 本地会话有效性与接口注入 18 项、全量 934 项通过，修正同步遗漏并复用过期判断；推进终端流状态教程                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.114 | CallerSessionValidity 接口编译及 17 项架构检查通过，推进现有本地会话实现教程；实现与专项测试仍待完成                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.113 | WebSocket 依赖编译及终端 HTTP/架构 54 项专项通过，推进可信会话有效性契约教程；生产接口与实现尚未写入                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.112 | 整理 README 为当前技术说明，移除教程流水与历史测试计数，统一文档职责并修正运行、部署及实现边界表述                                                                                                                                                                                                                                                                   |
| 2026-12-14 | 2.103 | ADR-0014 分离 desktop-local 与原生 DEK 装配；全量 883 项及双制品检查、20 项进程协议通过，未实现 macOS Adapter                                                                                                                                                                                                                                                        |
| 2026-12-14 | 2.83  | ADR-0013 统一跨平台 MINA 传输；参考五百轮启停及十二项回环/精简 Runtime 通过，生产手写和 macOS 实机验收待完成                                                                                                                                                                                                                                                         |
| 2026-12-14 | 2.82  | 完成 Windows NIO2 与 NoCloseExecutor 关闭竞争定位，提供无 SSH 握手复现及对照；未实施生产修复                                                                                                                                                                                                                                                                         |
| 2026-12-14 | 2.81  | 共享协议关闭已写入，三十项专项与全量 778 项断言通过；远端 Shell 释放验收完成，端口生命周期接线待实现                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.80  | 输入关闭检查已通过；真实回环三项两项复现远端 Shell 释放缺口，提供共享协议关闭修正；参考三项回环及十八项检查通过                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.79  | 通道已写入，九项正式组合测试八项通过、一项复现关闭期间仍接收新输入；停留当前步骤提供修正                                                                                                                                                                                                                                                                             |
| 2026-12-14 | 2.78  | 输出预算修复通过 53 项专项和全量 757 项；推进通道组合手写教程，参考七组检查通过，端口接线待完成                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.77  | 输出调用点已替换，但缓冲漏保留 started 导致生产编译失败；停留当前步骤提供完整修正块                                                                                                                                                                                                                                                                                  |
| 2026-12-14 | 2.76  | 共享纳秒转换及输入调用点已核验，专项 22 项和全量 757 项断言通过；两个输出重复转换调用点待手写收拢                                                                                                                                                                                                                                                                    |
| 2026-12-14 | 2.75  | 输入写入器新增九项实际回归，全量 751 项断言通过；共享时长转换契约及三个输入调用点待手写调整                                                                                                                                                                                                                                                                          |
| 2026-12-14 | 2.74  | 推进单任务有界输入写入教程；Java 21 参考编译及七组隔离检查通过，生产手写和真实通道接入待完成                                                                                                                                                                                                                                                                         |
| 2026-12-14 | 2.73  | 输出包装预算已修正，新增八项正式回归，输出专项 31 项及全量 742 项断言通过；MINA 后台关闭异常仍待定位                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.72  | 核验已写入输出包装，发现关闭预算赋值错误；停留本步提供修正，未改生产或宣称验证通过                                                                                                                                                                                                                                                                                   |
| 2026-12-14 | 2.71  | 推进输出生命周期包装教程；Java 21 参考编译及三项 MINA 管道关闭检查通过，生产手写和完整通道接入待完成                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.70  | 输出泵八项实际回归及全量 734 项断言通过；既有 MINA 测试关闭后台异常待定位，通道生命周期包装仍待完成                                                                                                                                                                                                                                                                  |
| 2026-12-14 | 2.69  | 推进包内单次终端输出泵；Java 21 参考编译及三项行为检查通过，生产手写及通道生命周期包装待完成                                                                                                                                                                                                                                                                         |
| 2026-12-14 | 2.68  | Shell 打开及父连接断开两项真实回环通过；全量 Maven 726 项零失败、三项平台跳过，通道读写包装待实现                                                                                                                                                                                                                                                                    |
| 2026-12-14 | 2.67  | 缓冲注释已修正；推进既有 SessionSlot 内部 Shell/PTY 打开，七项隔离 SDK 检查通过，生产方法及真实回环待完成                                                                                                                                                                                                                                                            |
| 2026-12-14 | 2.66  | 输出缓冲十五项实际专项及全量 Maven 724 项通过、三项平台跳过；三个字段注释待修正，真实通道仍待实现                                                                                                                                                                                                                                                                    |
| 2026-12-14 | 2.65  | 推进真实通道前置的有界输出缓冲；隔离参考八个场景通过，固定容量、确认消费、背压和 EOF 待生产手写                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.64  | 经授权统一 Execution 八份时长校验并删除三份重复方法；全量 Maven 709 项零失败、三项平台跳过，架构验证通过                                                                                                                                                                                                                                                             |
| 2026-12-14 | 2.63  | 构造预算已恢复、终端九项实际回归通过；规划统一 Execution 八份校验，提供完整手写方案                                                                                                                                                                                                                                                                                  |
| 2026-12-14 | 2.62  | 终端应用服务实际编译通过；新增九项回归六通过、三项复现关闭预算校验被注释，停在当前修正                                                                                                                                                                                                                                                                               |
| 2026-12-14 | 2.61  | 新增类型必须有作者和版本，禁止 Java var；同步本地协作约束、工程规范及上一轮参考示例                                                                                                                                                                                                                                                                                  |
| 2026-12-14 | 2.60  | 推进单个终端应用服务完整手写块；隔离参考十二项及现有模块编译通过，真实通道和 Spring 装配仍待实现                                                                                                                                                                                                                                                                     |
| 2026-12-14 | 2.59  | 连接归属实际接入及全量 Maven 690 项验证通过；补 Boot/HTTP/生命周期回归，前端构建通过，终端应用编排待手写                                                                                                                                                                                                                                                             |
| 2026-12-14 | 2.58  | 误导入及自抑制已修正，完整后端生产编译通过；显式断开仍误用字段预算，停在当前一行修正                                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.57  | 实际手写编译失败，定位内层误导入 Adapter、断开预算误用及异常自抑制保护缺失；暂停推进，等待当前修正                                                                                                                                                                                                                                                                   |
| 2026-12-14 | 2.56  | 连接归属接入隔离参考十七项及完整后端生产编译通过；补双语文案，整体手写及实际 HTTP 回归待完成                                                                                                                                                                                                                                                                         |
| 2026-12-14 | 2.55  | 归属六项、注册表六项和数据块四项实际回归通过；下一块整体迁移连接链路的可信身份及生命周期                                                                                                                                                                                                                                                                             |
| 2026-12-14 | 2.54  | 终端注册表六项及数据块四项回归通过，推进 SSH 调用者归属组件；参考编译及并发检查通过                                                                                                                                                                                                                                                                                  |
| 2026-12-14 | 2.53  | 内部端口模块编译通过，推进原子终端占位/活动登记；参考容量、归属、旧结果和并发检查通过                                                                                                                                                                                                                                                                                |
| 2026-12-14 | 2.52  | read 契约模块编译通过，推进内部终端端口及有清理责任的通道句柄，生产端口待手写                                                                                                                                                                                                                                                                                        |
| 2026-12-14 | 2.51  | write 契约模块编译通过，推进带消费确认位置的输出 read 契约；参考编译及范围/所有权检查通过                                                                                                                                                                                                                                                                            |
| 2026-12-14 | 2.50  | 字节载体四项所有权/清理专项通过，推进原始输入 write 契约与明确无写入拒绝；生产契约待手写                                                                                                                                                                                                                                                                             |
| 2026-12-14 | 2.49  | 生命周期门面模块编译通过，推进有界可清理的终端字节载体；参考编译及边界/清零检查通过，生产待手写                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.48  | 终端值类型模块编译通过，推进 open/resize/close 内聚公开门面及可信归属前置要求，生产门面待手写                                                                                                                                                                                                                                                                        |
| 2026-12-14 | 2.47  | 开始 1-7，终端标识和字符尺寸参考通过 Java 21 编译；生产代码待用户手写                                                                                                                                                                                                                                                                                                |
| 2026-12-14 | 2.46  | 收尾 1-6：用户取消信任验收、后端专项 184 项和前端 88 项通过；全量 Maven 658 项无失败，下一步 1-7                                                                                                                                                                                                                                                                     |
| 2026-12-14 | 2.45  | 用户确认临时主机取消及确认删除正常，D 页面主流程完成；按既有 E 清单收尾负向验收                                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.44  | 用户确认真实状态查询和显式断开正常，正常会话生命周期验收通过；删除页面及负向余项继续收尾                                                                                                                                                                                                                                                                             |
| 2026-12-14 | 2.43  | 用户确认重启后正常连接，记录重启再连接正常路径通过；其余 D/E 验收保留，1-7 尚未开始                                                                                                                                                                                                                                                                                  |
| 2026-12-14 | 2.42  | 用户截图确认真实 SSH 连接及跨视图状态一致，推进查询、断开和重启复用验收；终端交互尚未接通                                                                                                                                                                                                                                                                            |
| 2026-12-14 | 2.41  | 用户确认真实测试主机保存基本正常；归档 33 个验证日志至 logs 并更新本地输出约束，后续验收密码/信任/登录                                                                                                                                                                                                                                                               |
| 2026-12-14 | 2.40  | 推进最新一体开发窗口和测试主机保存，明确显式 bundled 配置启动；删除页面及真实连接仍待验收                                                                                                                                                                                                                                                                            |
| 2026-12-14 | 2.39  | 用户修正类型导入，删除及会话相关 75 项回归、构建通过，推进临时配置的原生弹窗与列表刷新验收                                                                                                                                                                                                                                                                           |
| 2026-12-14 | 2.38  | 核验删除弹窗及侧栏已写入，构建发现 HostItem 类型导入缺失，停留本步修正，尚未通过生产验证                                                                                                                                                                                                                                                                             |
| 2026-12-14 | 2.37  | 推进主机删除确认教程，补双语资源；参考整合类型检查、26 个场景及当前构建通过，生产代码待手写                                                                                                                                                                                                                                                                          |
| 2026-12-14 | 2.36  | 经授权完成剩余 UI 适配及假在线字段移除，87 项回归及构建通过；删除交互、浏览器与真实服务器验收保留                                                                                                                                                                                                                                                                    |
| 2026-12-14 | 2.35  | 会话编排及配置隔离共 28 项、构建通过，补双语资源，推进连接按钮与跨视图统一状态；生产 UI 待手写                                                                                                                                                                                                                                                                       |
| 2026-12-14 | 2.34  | 会话 Store 与 API 共 12 项及构建通过，推进全局防重入与未知结果保留的 SSH 操作编排                                                                                                                                                                                                                                                                                    |
| 2026-12-14 | 2.33  | 会话 API 的 6 项及构建通过，推进与主机配置分离的运行会话 Store 和状态待核对语义                                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.32  | 密码配置及侧栏接入构建与 33 项回归通过，准备 D 的会话 API，C/D 真实浏览器联合验收保留                                                                                                                                                                                                                                                                                |
| 2026-12-14 | 2.31  | 密码弹窗与 API 共 33 项、构建通过，推进完整详情快照加载、单次保存编排及侧栏入口                                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.30  | 密码 API 与信任回归共 22 项、构建通过，补双语资源，推进不持久化秘密的密码录入弹窗                                                                                                                                                                                                                                                                                    |
| 2026-12-14 | 2.29  | 侧栏探测确认接入构建与 17 项测试通过，生产源码操作模拟通过，推进显式密码保存前端 API                                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.28  | 确认弹窗双语及 API 共 17 项、构建通过，推进防重入的探测确认操作与侧栏挂载                                                                                                                                                                                                                                                                                            |
| 2026-12-14 | 2.27  | 前端首次信任 API 的 6 项回归与构建通过，补齐双语文案，推进受控指纹确认弹窗                                                                                                                                                                                                                                                                                           |
| 2026-12-14 | 2.26  | 密码入口 24 项及全量 654 项验证通过，完成任务 B 协议验收，推进任务 C 的首次信任前端 API                                                                                                                                                                                                                                                                              |
| 2026-12-14 | 2.25  | 同步凭据错误双语资源并新增 24 项 HTTP 回归，复现 JSON null 触发 NPE，停在当前修正                                                                                                                                                                                                                                                                                    |
| 2026-12-14 | 2.24  | 严格 JSON 新增 11 项、全量 630 项验证通过，推进受保护密码保存 Controller 及业务拒绝映射                                                                                                                                                                                                                                                                              |
| 2026-12-14 | 2.23  | 补齐双语资源与 13 项正文防护回归，全量 619 项验证通过，推进 Boot 配置的严格 JSON 输入规则                                                                                                                                                                                                                                                                            |
| 2026-12-14 | 2.22  | 请求清理新增 5 项、合并 21 项验证通过，推进密码正文 64 KiB 上限与统一双语 413 响应                                                                                                                                                                                                                                                                                   |
| 2026-12-14 | 2.21  | 标准绑定新增 8 项、合并 96 项回归通过，推进 RequestBodyAdvice 请求结束清理，四条参考生命周期路径通过                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.20  | 收敛为标准 RequestBody/Jackson 属性绑定，撤销整段手写 Reader 推进；大小及生命周期约束在框架边界落实                                                                                                                                                                                                                                                                  |
| 2026-12-14 | 2.19  | 两项解析器边界回归通过，推进密码请求只读转换器及 Spring 7 MVC 注册，参考装配验证通过                                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 2.18  | 两项解析器边界测试复现缓冲区少一个字节导致超限误接受，停在当前手写修正，尚未接 HTTP 转换器                                                                                                                                                                                                                                                                           |
| 2026-12-14 | 2.17  | 核验密码请求载体编译通过，推进有界 Jackson 流式解析；15 个参考场景通过，生产解析器及路由待手写                                                                                                                                                                                                                                                                       |
| 2026-12-14 | 2.16  | 恢复教程模式，推进可清理的密码请求载体；受限解析及 HTTP 路由待后续手写核验                                                                                                                                                                                                                                                                                           |
| 2026-12-14 | 2.15  | 接受并实施 ADR-0012，统一枚举、I18n、HTTP 门面、SSH 超时及公钥探测诊断映射；任务 B 下一步为受控密码入口                                                                                                                                                                                                                                                              |
| 2026-12-14 | 2.14  | 新增九个探测 HTTP 场景，合并 97 项验证通过，推进主机身份问题目录及 Controller 统一响应教程                                                                                                                                                                                                                                                                           |
| 2026-12-14 | 2.13  | 经授权实现 HttpProblemSpec 和完整问题响应入口，组件及接口 88 项、全量 Maven 验证通过；错误目录与超时配置待后续教程                                                                                                                                                                                                                                                   |
| 2026-12-14 | 2.12  | 细化 SSH 操作超时集中配置与不可变 HTTP 问题定义，要求统一完整响应入口并消除 Controller 模板包装                                                                                                                                                                                                                                                                      |
| 2026-12-14 | 2.11  | 统一调用者解析的实际 81 项验证通过，推进公钥探测路由正常及业务拒绝分支教程                                                                                                                                                                                                                                                                                           |
| 2026-12-14 | 2.10  | 两个 Controller 已接入公共响应，新增确认 HTTP 19 项及合并 80 项验证通过，推进调用者身份值类型教程                                                                                                                                                                                                                                                                    |
| 2026-12-14 | 2.09  | 经授权统一 Java/Rust 本地 API 协议定义，增加共用样本契约验证，全量 Maven、40 项原生测试及双制品检查通过                                                                                                                                                                                                                                                              |
| 2026-12-14 | 2.08  | 接受 ADR-0011，将 REST 公共组件及维护风险管控纳入任务 B，明确工具、组合和抽象父类的复用边界及确认入口实际缺口                                                                                                                                                                                                                                                        |
| 2026-12-18 | 2.07  | 经授权落地会话失效六处 UI 接入，浏览器模拟验收及九项双语表单回归通过，推进任务 B                                                                                                                                                                                                                                                                                     |
| 2026-12-18 | 2.06  | 准备会话失效 UI 六份完整参考代码并通过类型检查，保留教程手写及页面验收边界                                                                                                                                                                                                                                                                                           |
| 2026-12-18 | 2.05  | 请求拦截五项新增测试及构建通过，推进共享会话失效提示组件                                                                                                                                                                                                                                                                                                             |
| 2026-12-18 | 2.04  | 本地会话共享状态三项测试及构建通过，推进请求前拦截与拒绝标记接入                                                                                                                                                                                                                                                                                                     |
| 2026-12-18 | 2.03  | 请求错误解析六项新增专项及前端构建通过，推进本地会话拒绝的共享内存状态                                                                                                                                                                                                                                                                                               |
| 2026-12-18 | 2.02  | 开始 1-6 会话失效子任务 A，限定首块为安全错误码解析与本地认证拒绝识别                                                                                                                                                                                                                                                                                                |
| 2026-12-18 | 2.01  | 明确教程管功能目标、ADR 管工程方案，保留架构与双部署边界，取消强制照搬 HTTP 轮询的安排                                                                                                                                                                                                                                                                               |
| 2026-12-18 | 2.00  | 重新核对原教程，统一当前进度为 1-6，固定 A→J 功能顺序并纠正 1-7 HTTP 轮询和第二章正文边界                                                                                                                                                                                                                                                                            |
| 2026-12-18 | 1.99  | 实测新版便携包正常关闭帧、Web 服务优雅关闭、零退出码和实际存储锁释放通过                                                                                                                                                                                                                                                                                             |
| 2026-12-18 | 1.98  | 验证新版一体包内关闭监听器及全部文件完整性，推进真实优雅退出日志验收                                                                                                                                                                                                                                                                                                 |
| 2026-12-18 | 1.97  | Tauri 显式 shutdown 调用及双制品编译、五项关闭回归通过，推进新制品联合验收                                                                                                                                                                                                                                                                                           |
| 2026-12-18 | 1.96  | 本地关闭监听器四项装配及相关 27 项专项通过，推进 Tauri 显式关闭调用                                                                                                                                                                                                                                                                                                  |
| 2026-12-18 | 1.95  | 更新进程 fixture 并通过五项有界关闭专项，推进本地 Java 监听器注册                                                                                                                                                                                                                                                                                                    |
| 2026-12-18 | 1.94  | 关闭监听器十项专项通过，推进 Rust 保留 stdin 与显式有界关闭教程                                                                                                                                                                                                                                                                                                      |
| 2026-12-18 | 1.93  | 关闭读取器七项专项及 Bootstrap 164 项通过，推进尚未注册的关闭监听器教程                                                                                                                                                                                                                                                                                              |
| 2026-12-18 | 1.92  | 规划复用受控 stdin 的优雅关闭协议，开始关闭指令读取器教程                                                                                                                                                                                                                                                                                                            |
| 2026-12-18 | 1.91  | 实测一体便携包主窗口、Java 父子关系、环回监听及正常关窗后的进程和端口回收通过                                                                                                                                                                                                                                                                                        |
| 2026-12-18 | 1.90  | 验证新版一体 ZIP 内实际 Origin、185 个文件哈希和当前构建一致性，推进真实窗口验收                                                                                                                                                                                                                                                                                     |
| 2026-12-18 | 1.89  | 一体版 CSP 受控构建、54 项前端测试及双制品检查通过，推进刷新一体便携包                                                                                                                                                                                                                                                                                               |
| 2026-12-18 | 1.88  | 打包页面来源三项回归及 Bootstrap 157 项通过，推进一体版 CSP 教程                                                                                                                                                                                                                                                                                                     |
| 2026-12-18 | 1.87  | 实现 Windows 双制品便携 ZIP 入口、白名单文件布局及压缩内容完整性验证                                                                                                                                                                                                                                                                                                 |
| 2026-12-18 | 1.86  | 按用户要求直接实现并执行一体包资源准备脚本，统一构建、Runtime、预检及重复执行保护                                                                                                                                                                                                                                                                                    |
| 2026-12-18 | 1.85  | 前端认证九项及全部三十七项回归、构建通过，推进真实后端 JAR 与 Java 21 Runtime 输入准备教程                                                                                                                                                                                                                                                                           |
| 2026-12-18 | 1.84  | 原生认证协议三项与双制品编译通过，推进前端逐请求认证、目标校验及禁止重定向教程                                                                                                                                                                                                                                                                                       |
| 2026-12-18 | 1.83  | 进程认证三项专项通过，推进限定主窗口的短期 IPC 认证适配与纯客户端 null 契约教程                                                                                                                                                                                                                                                                                      |
| 2026-12-18 | 1.82  | 原生令牌十项专项及纯客户端编译通过，推进进程所有者存活检查后的认证头取用教程                                                                                                                                                                                                                                                                                         |
| 2026-12-18 | 1.81  | 双制品 Tauri 装配编译及打包守卫通过，推进原生 Zeroizing Bearer 请求头构造教程                                                                                                                                                                                                                                                                                        |
| 2026-12-18 | 1.80  | 数据目录参数及十二项进程验证通过，推进一体包安装资源、Tauri 状态及退出回收教程                                                                                                                                                                                                                                                                                       |
| 2026-12-18 | 1.79  | 前端 Endpoint 八项及全部二十八项回归、构建通过，推进一体包应用数据目录显式传入教程                                                                                                                                                                                                                                                                                   |
| 2026-12-18 | 1.78  | 核对纯客户端 setup 与只读命令并通过双制品编译，推进前端原生 Endpoint 解析与共享请求层教程                                                                                                                                                                                                                                                                            |
| 2026-12-18 | 1.77  | Endpoint 双制品五项及配置七项回归通过，推进纯客户端 Tauri 启动状态与只读地址查询教程                                                                                                                                                                                                                                                                                 |
| 2026-12-18 | 1.76  | 外部配置七项专项及双制品编译通过，推进按制品构造的共享 BackendEndpoint 契约教程                                                                                                                                                                                                                                                                                      |
| 2026-12-18 | 1.75  | 进程就绪装配九项与原生二十三项回归通过，推进纯客户端外部服务配置读取教程                                                                                                                                                                                                                                                                                             |
| 2026-12-17 | 1.74  | 就绪读取七项及一体分支二十项原生验证通过，推进同一截止时间内的进程就绪装配教程                                                                                                                                                                                                                                                                                       |
| 2026-12-17 | 1.73  | 接受 ADR-0010 并落地双制品配置、编译裁剪和防混入守卫；纯客户端开发二进制构建及相关验证通过                                                                                                                                                                                                                                                                           |
| 2026-12-17 | 1.72  | 按用户要求优先统一运行时 Endpoint 与可配置远程 URL，明确环回限制仅属于本地启动分支                                                                                                                                                                                                                                                                                   |
| 2026-12-17 | 1.71  | 就绪发送端十二项及 Bootstrap 一百五十四项回归通过，推进原生绝对截止时间读取与严格帧校验教程                                                                                                                                                                                                                                                                          |
| 2026-12-17 | 1.70  | 约定 LSRD 七字节就绪帧及 stdout/stderr 分流，推进 Java ApplicationReadyEvent 发送端教程，代码待手写                                                                                                                                                                                                                                                                  |
| 2026-12-17 | 1.69  | 经授权引入直接依赖 dunce 并修复 Java/JAR 路径，Cargo 检查及原生十三项专项全部通过                                                                                                                                                                                                                                                                                    |
| 2026-12-17 | 1.68  | 新增 Windows 进程生命周期专项并复现 verbatim 路径导致 JAR 主类加载失败，停留本步指导使用 dunce 修正                                                                                                                                                                                                                                                                  |
| 2026-12-17 | 1.67  | 原生令牌检查与七个故障专项通过，推进持有 Child、发送启动帧及失败回收的进程所有权教程                                                                                                                                                                                                                                                                                 |
| 2026-12-17 | 1.66  | CORS 与注册二十一项、Bootstrap 一百四十二项及依赖回归通过，推进 Tauri 原生启动令牌与帧发送教程                                                                                                                                                                                                                                                                       |
| 2026-12-17 | 1.65  | 过滤器十项及装配架构二十三项通过，推进来源优先的受限 CORS 与单次注册教程                                                                                                                                                                                                                                                                                             |
| 2026-12-17 | 1.64  | 启动装配六项验证通过，推进环回来源校验、Bearer 认证与 Principal 身份适配教程                                                                                                                                                                                                                                                                                         |
| 2026-12-17 | 1.63  | 沿用统一 configuration 目录，复现跨包调用 readWithin 可见性编译错误，待教程修正                                                                                                                                                                                                                                                                                      |
| 2026-12-17 | 1.62  | 有界等待六项及会话十九项验证通过，推进受控 stdin 初始化与 Spring 关闭顺序教程                                                                                                                                                                                                                                                                                        |
| 2026-12-17 | 1.61  | 对齐 Bootstrap 用户目录调整与测试包，核验启动帧并推进解析器有界等待教程                                                                                                                                                                                                                                                                                              |
| 2026-12-17 | 1.60  | 本地会话七项及架构十七项验证通过，推进固定长度受控启动帧解析教程                                                                                                                                                                                                                                                                                                     |
| 2026-12-17 | 1.59  | 实际环回监听验收通过，推进受控随机令牌的摘要校验、有效期和调用者身份教程                                                                                                                                                                                                                                                                                             |
| 2026-12-17 | 1.58  | 新 JAR 已含环回配置，定位剩余为运行时激活或覆盖差异，指导明确参数重启验收                                                                                                                                                                                                                                                                                            |
| 2026-12-17 | 1.57  | 核验源配置正确但运行旧 JAR 仍监听通配地址，定位为待重新打包重启，停留本步验收                                                                                                                                                                                                                                                                                        |
| 2026-12-17 | 1.56  | 首次信任装配五项及受影响 Reactor 回归通过，推进 local-windows 环回监听配置教程                                                                                                                                                                                                                                                                                       |
| 2026-12-17 | 1.55  | 首次信任应用十八项、Execution 二百三十五项及架构检查通过，推进单例 Bean 装配教程                                                                                                                                                                                                                                                                                     |
| 2026-12-17 | 1.54  | 首次信任公开门面六项契约测试通过，推进单一应用服务的探测和确认编排教程                                                                                                                                                                                                                                                                                               |
| 2026-12-17 | 1.53  | Host 信任写入新增八项及全部九十七项验证通过，推进 Execution 首次信任公开契约教程                                                                                                                                                                                                                                                                                     |
| 2026-12-17 | 1.52  | 确认注册表九项及架构十七项验证通过，推进既有 Host 门面中的受控信任写入教程                                                                                                                                                                                                                                                                                           |
| 2026-12-17 | 1.51  | 确认注册表九个专项测试八通过，复现碰撞判断变量误用，等待修正并移除跨模块 internal 导入                                                                                                                                                                                                                                                                               |
| 2026-12-17 | 1.50  | 探测六项专项与 Execution 回归通过，推进绑定会话、限时限量及单次消费的内部确认记录教程                                                                                                                                                                                                                                                                                |
| 2026-12-17 | 1.49  | 新增三个公钥探测回环测试，复现纳秒值误配毫秒单位导致超时失效，等待教程修正后再推进                                                                                                                                                                                                                                                                                   |
| 2026-12-17 | 1.48  | 探测端口三个专项测试通过，推进拒绝认证、有限并发和有界等待的 MINA 公钥探测适配器                                                                                                                                                                                                                                                                                     |
| 2026-12-17 | 1.47  | 密码保存关联及 Windows 装配共 14 个专项测试通过，推进未信任主机公钥探测契约                                                                                                                                                                                                                                                                                          |
| 2026-12-17 | 1.46  | 主机关联七个新增测试及 Host 全部 89 个测试通过，推进密码保存关联编排与确定性失败补偿                                                                                                                                                                                                                                                                                 |
| 2026-12-17 | 1.45  | 密码管理用例六个专项测试通过，推进主机凭据关联的地址快照校验、拒绝覆盖和幂等设计                                                                                                                                                                                                                                                                                     |
| 2026-12-17 | 1.44  | 按新增并登录闭环推进密码认证，安排公开凭据管理用例、临时材料清理和 Windows 装配教程                                                                                                                                                                                                                                                                                  |
| 2026-12-17 | 1.43  | 直接重写 V1 并完成全层离线配置适配，隔离全量构建、前端测试和真实页面验收通过；凭据录入与首次信任待实现                                                                                                                                                                                                                                                               |
| 2026-12-17 | 1.42  | 经授权落地 Host 门面、应用服务和 SQLite 映射及 SQL，Java 21 生产代码编译通过，迁移与其他调用方待同步                                                                                                                                                                                                                                                                 |
| 2026-12-17 | 1.41  | 新 Host 独立领域编译通过，推进配置查询与连接准备契约分离及 SQLite 映射重写                                                                                                                                                                                                                                                                                           |
| 2026-12-17 | 1.40  | 按用户要求撤销未发布代码的兼容方案，直接重写模型及调用方，取消历史指纹还原和 Deprecated 桥接                                                                                                                                                                                                                                                                         |
| 2026-12-17 | 1.39  | 历史信任还原及现有领域目标共 32 个测试通过，推进 Host 状态分离和安全编辑，旧调用设置迁移退出点                                                                                                                                                                                                                                                                       |
| 2026-12-17 | 1.38  | 主机信任专项及连接目标共 21 个测试通过，明确旧指纹缺少密钥类型的还原兼容规则                                                                                                                                                                                                                                                                                         |
| 2026-12-17 | 1.37  | 地址值类型提取通过 Host 全部 90 个测试，推进绑定目标地址的内部主机信任值对象                                                                                                                                                                                                                                                                                         |
| 2026-12-17 | 1.36  | 接受 ADR-0009，规划离线保存、受控凭据录入与首次连接信任，先提取目标地址值类型，业务改造待教程实施                                                                                                                                                                                                                                                                    |
| 2026-12-17 | 1.35  | 经授权补齐前端主机写接口及 204 处理，新增五个专项场景通过，待表单与实际写入联调                                                                                                                                                                                                                                                                                      |
| 2026-12-16 | 1.34  | 经授权接入真实主机列表、选择同步与中英文状态，构建及三个专项场景通过，浏览器核验空列表和刷新                                                                                                                                                                                                                                                                         |
| 2026-12-16 | 1.33  | 前端请求层及 8081 开发代理已核验，推进真实列表 Store、选择同步与中英文加载状态                                                                                                                                                                                                                                                                                       |
| 2026-12-16 | 1.32  | 会话协议 29 个用例通过，开始 1-6 前端请求层、Vite 开发代理和主机查询 API                                                                                                                                                                                                                                                                                             |
| 2026-12-16 | 1.31  | 会话目录对齐并通过 28 个协议与架构检查，确定建立连接 POST 的输入、成功和安全失败响应                                                                                                                                                                                                                                                                                 |
| 2026-12-16 | 1.30  | 会话状态与断开的 11 个 MVC 用例通过，登记用户 DTO 分包及待对齐的会话物理目录                                                                                                                                                                                                                                                                                         |
| 2026-12-16 | 1.29  | 主机 CRUD 共 46 个 HTTP 验证通过，推进独立 SSH 会话状态与幂等断开接口                                                                                                                                                                                                                                                                                                |
| 2026-12-16 | 1.28  | 主机创建与查询共 33 个真实 HTTP 用例通过；推进共享配置请求及修改、删除接口                                                                                                                                                                                                                                                                                           |
| 2026-12-16 | 1.27  | 完成主机列表与详情的六个真实 HTTP 验证，推进 1-6 创建配置接口与请求校验                                                                                                                                                                                                                                                                                              |
| 2026-12-16 | 1.26  | 验证 Lombok 构造器及公开 SSH 会话用例，30 个专项测试通过；开始 1-6 主机查询 HTTP 适配                                                                                                                                                                                                                                                                                |
| 2026-12-16 | 1.25  | 完成主机配置删除及九个专项测试，Host 90 个测试通过；推进 1-5 公开 SSH 会话应用门面                                                                                                                                                                                                                                                                                   |
| 2026-12-16 | 1.24  | 按用户最新要求回到第一章，核对 1-5 正文并登记 1-5 至 1-7 验收缺口，先补齐主机配置删除用例                                                                                                                                                                                                                                                                            |
| 2026-12-16 | 1.23  | 按用户要求暂停扩展并转入原教程第二章，确认 2-1、2-2 标题，等待 2-1 正文后开始章节教学                                                                                                                                                                                                                                                                                |
| 2026-12-16 | 1.22  | 完成 SSH 会话 Adapter 的 Spring 启停装配，验证 Profile、缺失依赖、客户端销毁顺序和真实回环会话关闭                                                                                                                                                                                                                                                                   |
| 2026-12-16 | 1.21  | 完成 local-storage 两个消费者迁移、架构与生命周期校验，并验证 Windows 凭据 Spring 装配和容器重建后读取                                                                                                                                                                                                                                                               |
| 2026-12-16 | 1.20  | 接受 ADR-0008，提取 local-storage 技术模块，复用所有者文件权限与目录独占锁                                                                                                                                                                                                                                                                                           |
| 2026-12-16 | 1.19  | 明确模块内凭据 Bean 配置与 Bootstrap 目录生命周期分工，通过中立输入保持 internal 封装                                                                                                                                                                                                                                                                                |
| 2026-12-16 | 1.18  | 完成 Windows Credential Manager DEK Adapter，并建立真实密钥链、新 JVM 读取、原生错误及内存释放专项测试                                                                                                                                                                                                                                                               |
| 2026-12-16 | 1.17  | 将日志异常迁移独立排期，完成文件存储并发及故障恢复验收，独立标记第 1-4 节核心完成并推进 Windows DEK 与重启连接链路                                                                                                                                                                                                                                                   |
| 2026-12-16 | 1.16  | 扩充 ADR-0007 的八项执行约定，明确静态校验局限、中断恢复、脱敏预算、错误码兼容与审计失败一致性                                                                                                                                                                                                                                                                       |
| 2026-12-15 | 1.15  | 提出 ADR-0007，整体规划上下文失败契约、统一协议错误、日志与诊断责任、关联 ID 和分阶段迁移                                                                                                                                                                                                                                                                            |
| 2026-12-15 | 1.14  | 为本地凭据存储加入失败分类、异常链及 SLF4J 脱敏操作日志，修正权限判断与临时文件权限，补充真实文件及诊断测试                                                                                                                                                                                                                                                          |
| 2026-12-15 | 1.13  | 完成凭据正文与 AES-GCM 文件编解码，通过 38 个专项测试，下一步实现文件存储与跨资源故障处理                                                                                                                                                                                                                                                                            |
| 2026-12-15 | 1.12  | 接受 ADR-0006，确定每凭据独立 DEK、操作系统密钥链与 AES-256-GCM 凭据文件的混合存储架构                                                                                                                                                                                                                                                                               |
| 2026-12-15 | 1.11  | 提出 ADR-0006，选择平台专用凭据 Adapter，并以 Windows 当前用户 DPAPI 作为首个实现                                                                                                                                                                                                                                                                                    |
| 2026-12-15 | 1.10  | 在 Execution 定义可替换的 SSH Credential Store Port，并以只读解析与写管理接口隔离最小权限                                                                                                                                                                                                                                                                            |
| 2026-12-14 | 1.9   | 完成 Host Repository 并发写入、写锁超时与释放后恢复测试，并记录同一 Host 后写覆盖风险                                                                                                                                                                                                                                                                                |
| 2026-12-14 | 1.8   | 建立 Host 应用服务事务边界，验证写事务、只读事务及持久化异常回滚语义                                                                                                                                                                                                                                                                                                 |
| 2026-12-14 | 1.7   | 完成 Host SQLite Repository Adapter、Spring Boot 数据源与 Flyway 装配，并通过真实 SQLite 及公开应用用例验证                                                                                                                                                                                                                                                          |
| 2026-12-14 | 1.6   | 完成 Host SQLite 首版表结构、Flyway 迁移与约束集成测试，固化迁移版本全库唯一规则                                                                                                                                                                                                                                                                                     |
| 2026-12-14 | 1.5   | 固化业务模块目录与内聚应用门面约定，补充 Host 模块导航，并完成主机管理内存用例                                                                                                                                                                                                                                                                                       |
| 2026-11-18 | 1.4   | 接受 ADR-0005，确立自包含桌面与远程服务双部署拓扑，并以 SQLite 规划本地主机配置持久化                                                                                                                                                                                                                                                                                |
| 2026-11-18 | 1.3   | 完成教程第 1-3 节，交付安全 SSH 会话适配器、并发与资源释放验证及真实服务器冒烟说明                                                                                                                                                                                                                                                                                   |
| 2026-11-18 | 1.2   | 接受 ADR-0004，将代码智能体划入未来独立 LinkCode 仓库，LinkSSH 保持 SSH 与运维边界                                                                                                                                                                                                                                                                                   |
| 2026-11-17 | 1.1   | 开始教程第 1-3 节，以 ADR-0003 确立 Apache MINA SSHD 与安全连接边界                                                                                                                                                                                                                                                                                                  |
| 2026-11-17 | 1.0   | 完成教程第 1-2 节，多面板 UI、主题、国际化、设置与 Tauri 交互通过验收                                                                                                                                                                                                                                                                                                |
| 2026-11-17 | 0.9   | 将简体中文与英文国际化纳入桌面端基础设施，并以 ADR-0002 固化实现边界                                                                                                                                                                                                                                                                                                 |
| 2026-11-17 | 0.8   | 开始教程第 1-2 节，增加桌面端多面板界面与四主题系统迭代                                                                                                                                                                                                                                                                                                              |
| 2026-11-16 | 0.7   | 完成教程第 1-1 节，前后端工程、静态 UI、状态管理与全量构建均通过验收                                                                                                                                                                                                                                                                                                 |
| 2026-11-16 | 0.6   | 确定以 shadcn/ui Dashboard 为主要视觉基线，并以 Codex Proxy RS 作为辅助参考                                                                                                                                                                                                                                                                                          |
| 2026-11-16 | 0.5   | 增加 P0.2 桌面端静态界面骨架，限定 UI 教程练习范围                                                                                                                                                                                                                                                                                                                   |
| 2026-11-16 | 0.4   | 增加 P0.1 桌面端基础工程，明确前后端同仓库、独立构建                                                                                                                                                                                                                                                                                                                 |
| 2026-11-16 | 0.3   | 完成 P0 工程骨架、模块验证、ArchUnit 架构守卫及统一代码和构建规范                                                                                                                                                                                                                                                                                                    |
| 2026-11-16 | 0.2   | 统一 AI 项目命名空间，并确立 `${revision}` 与 Flatten Maven Plugin 版本策略                                                                                                                                                                                                                                                                                          |
| 2026-11-16 | 0.1   | 建立项目规划、范围、模块边界和迭代路线                                                                                                                                                                                                                                                                                                                               |
