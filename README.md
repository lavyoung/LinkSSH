# LinkSSH

LinkSSH 是面向开发者和运维人员的 AI SSH 智能终端项目，采用 Java 21、Spring Boot、DDD 和模块化单体架构，桌面端使用 Tauri
2、React 和 TypeScript。

已提供主机配置、密码凭据录入、服务器身份确认及 SSH 连接、查询和断开能力。后端已提供 Shell/PTY 和终端打开、关闭 HTTP
入口；桌面终端输入输出、AI Agent、治理与审计业务链路尚未接通。功能范围、完成定义和实施顺序统一见[项目规划](PROJECT_PLAN.md)
，README 只说明当前工程的职责、使用方式和限制。

本仓库专注于 SSH 与运维 Agent。代码理解和 Coding Agent 由未来独立的 LinkCode 仓库承载，不作为 LinkSSH 模块加入。

## 工程结构

| 模块                                             | 职责与说明                                                    |
|--------------------------------------------------|---------------------------------------------------------------|
| [shared-kernel](linkssh-shared-kernel/README.md) | 少量稳定的共享领域原语                                        |
| [host](linkssh-host/README.md)                   | 主机配置、凭据引用和已确认的服务器公钥                        |
| [execution](linkssh-execution/README.md)         | SSH 会话、Shell/PTY、凭据适配；命令执行和文件传输的所属上下文 |
| [governance](linkssh-governance/README.md)       | 风险分级、授权和人工审批的所属上下文                          |
| [agent](linkssh-agent/README.md)                 | Agent 运行、对话和工具调用的所属上下文                        |
| [audit](linkssh-audit/README.md)                 | 操作审计和执行追踪的所属上下文                                |
| [local-storage](linkssh-local-storage/README.md) | 本地文件权限与目录独占锁技术支持                              |
| [interfaces](linkssh-interfaces/README.md)       | REST 入站适配及统一 HTTP 问题响应                             |
| [bootstrap](linkssh-bootstrap/README.md)         | Spring Boot 启动、数据源、配置和生命周期装配                  |
| [desktop](linkssh-desktop/README.md)             | React 页面、Tauri 原生端与桌面制品                            |

业务模块通过根包公开契约协作，实现保留在 `internal`。Spring Modulith 和 ArchUnit 验证模块与分层边界；桌面端使用独立的
npm/Cargo 构建体系，不加入 Maven Reactor。

## 部署与数据

桌面制品在构建时选择，页面不提供本地/远程切换：

- 一体包携带客户端、Java 后端、精简 Java 21 Runtime 和 SQLite，由 Tauri 启动后端并连接受控环回随机端口，不要求终端用户安装
  JDK 或外部数据库。
- 纯客户端包只有 React/Tauri，排除 Java 后端、Runtime、SQLite JDBC 及本地启动链路，从外部配置读取远程服务地址。完整远程认证与服务端
  Vault 仍待实现。

SQLite 仅由 Java 后端访问，只保存主机配置及凭据引用。本地凭据正文进入 AES-256-GCM 加密文件，操作系统密钥链仅保存每个凭据独立的
DEK。Windows Adapter 已实现；macOS Keychain 尚未实现，不能据此宣称跨平台交付可用。本地与远程数据相互独立，不自动同步，连接失败不静默切换部署模式。

设计依据见 [ADR-0005](docs/adr/0005-dual-deployment-topology.md)、[ADR-0006](docs/adr/0006-platform-native-credential-storage.md)
和 [ADR-0010](docs/adr/0010-build-time-desktop-distributions.md)。

## 构建与运行

后端开发需要 JDK 21、Maven 3.9+；Maven Enforcer 校验版本基线。在仓库根目录执行：

```powershell
mvn clean verify
```

该命令包含模块测试、Spring Modulith、ArchUnit 和构建基线检查。局部验证使用：

```powershell
mvn -pl <module> -am test
```

仅调试后端基础配置时，可在构建后运行：

```powershell
java -jar .\linkssh-bootstrap\target\linkssh-bootstrap-0.1.0-SNAPSHOT.jar
```

默认端口为 `8081`。未启用 `desktop-local` 时不装配本地凭据与 SSH 入口，该命令不构成完整远程 SSH
服务。桌面联调请按[桌面开发说明](linkssh-desktop/README.md)启动；一体包的认证初始化由 Tauri 受控 stdin
协议完成，不能用普通手动启动替代。安装包及便携 ZIP
的入口、输出位置与要求见[桌面交付说明](linkssh-desktop/packaging/README.md)。

## 文档导航

- [项目规划](PROJECT_PLAN.md)：范围、里程碑、进度和完成定义。
- [架构决策](docs/adr/README.md)：技术选择、安全边界和实施约束。
- [代码与构建规范](docs/development/code-and-build-standards.md)：日常工程规则。
- [SSH 连接验收](docs/development/ssh-connection-acceptance.md)：真实页面与隔离验证的证据边界。
- [协议契约](docs/contracts/README.md)：Java/Rust 共用的合成测试样本。

新增模块、改变依赖方向或引入规划外能力前，先更新项目规划并记录 ADR。
