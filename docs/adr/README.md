# Architecture Decision Records

本目录记录 LinkSSH 已作出的重要架构决策。ADR 与根目录
`PROJECT_PLAN.md` 共同构成项目的架构管控机制。

## 使用规则

以下变更必须先创建或更新 ADR：

- 新增、拆分或合并限界上下文
- 改变模块依赖方向
- 引入核心框架、数据库或通信协议
- 改变安全边界或凭据管理方式
- 从模块化单体拆分微服务
- 引入当前规划明确排除的能力

## 状态

- `Proposed`：讨论中，不能作为实施依据
- `Accepted`：已经批准，应按决策实施
- `Superseded`：已被后续 ADR 取代
- `Deprecated`：不再推荐，但尚未被其他 ADR 替代
- `Rejected`：经过评估后不采用

## 命名约定

```text
NNNN-short-kebab-case-title.md
```

ADR 编号一经使用不得重复。决策变化时新增 ADR，不重写历史。

## 索引

| 编号                                                       | 决策                                               | 状态       |
|------------------------------------------------------------|----------------------------------------------------|------------|
| [0001](0001-modular-monolith-ddd-java21.md)                | 采用模块化单体、DDD 与 Java 21                     | Accepted   |
| [0002](0002-desktop-internationalization.md)               | 桌面端采用资源键驱动的中英文国际化                 | Accepted   |
| [0003](0003-apache-mina-sshd-client.md)                    | 采用 Apache MINA SSHD 实现安全 SSH 连接            | Accepted   |
| [0004](0004-separate-linkcode-repository.md)               | 将代码智能体作为独立 LinkCode 仓库建设             | Accepted   |
| [0005](0005-dual-deployment-topology.md)                   | 同时支持自包含桌面与远程服务部署                   | Accepted   |
| [0006](0006-platform-native-credential-storage.md)         | 本地凭据采用系统密钥链 DEK 与 AES-GCM 文件混合存储 | Accepted   |
| [0007](0007-error-handling-and-operational-logging.md)     | 统一失败契约、诊断日志与协议错误映射               | Proposed   |
| [0008](0008-reusable-local-storage-support.md)             | 提取可复用的本地文件安全与目录锁模块               | Accepted   |
| [0009](0009-host-enrollment-and-first-use-trust.md)        | 主机离线配置、受控凭据录入与首次连接信任           | Accepted   |
| [0010](0010-build-time-desktop-distributions.md)           | 构建时选择一体桌面包或纯客户端包                   | Accepted   |
| [0011](0011-rest-component-reuse-and-maintainability.md)   | 统一 REST 技术组件与复用边界，控制维护风险         | Accepted   |
| [0012](0012-localized-http-problem-facade.md)              | 枚举、统一 I18n 与公开 HTTP 问题响应门面           | Accepted   |
| [0013](0013-cross-platform-ssh-io-transport.md)            | 统一官方 MINA 传输，兼顾 Windows 与 macOS          | Accepted   |
| [0014](0014-desktop-local-and-platform-assembly.md)        | 分离本地桌面通用装配与平台密钥存储                 | Accepted   |
| [0015](0015-interactive-terminal-transport.md)             | 交互终端传输、认证与消费确认                       | Accepted   |
| [0016](0016-terminal-stream-ownership-and-flow-control.md) | 终端流所有权、消费确认与有界关闭                   | Accepted   |
| [0017](0017-cohesive-terminal-cleanup-and-lifecycle.md)    | 收拢终端清理与生命周期管理                         | Superseded |
| [0018](0018-websocket-terminal-simplification.md)          | 保留 WebSocket，收拢终端运行与清理职责             | Accepted   |

## 模板

```markdown
# ADR-NNNN：标题

- 状态：Proposed
- 日期：YYYY-MM-DD
- 决策者：LinkSSH Maintainers

## 背景

描述问题、约束和需要作出决策的原因。

## 决策

描述选定方案和必须遵守的规则。

## 后果

### 正面影响

### 代价与风险

## 备选方案

列出评估过但未采用的方案及原因。

## 验证方式

说明如何通过测试、工具或评审验证决策得到执行。

## 重新评估条件

说明何时需要重新审视该决策。
```

