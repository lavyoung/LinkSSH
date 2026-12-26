# LinkSSH Agent

`linkssh-agent` 是 Agent 运行、对话、上下文和工具调用的所属上下文。现有工程仅提供模块边界声明，尚无公开应用 API、模型适配器或实际
Agent 运行链路；详细范围见[项目规划](../PROJECT_PLAN.md)。

## 公开边界与目录

模块根包为 `com.lavyoung.ai.linkssh.agent`，已存在的 `package-info.java` 声明模块依赖。公开契约随实际用例加入根包，实现放入
`internal`，再按领域、应用和基础设施职责组织，不预建空模型或目录。

## 依赖与约束

依赖 Shared Kernel、Execution 和 Governance 的公开 API，不直接依赖 Host。Spring AI 为首期运行时，框架与模型客户端只能放在基础设施适配器，领域和应用契约不依赖
SDK。

远程操作通过受治理的工具能力提交，可信应用代码重新执行授权和参数校验。Agent 不直接创建或持有 SSH
Client，不访问凭据正文，不绕过人工审批。不得提前增加 RAG、多 Agent 或另一套 Agent 框架；引入规划外能力前更新规划与 ADR。

## 验证

在仓库根目录验证模块及依赖：

```powershell
mvn -pl linkssh-agent -am test
```

完整模块与分层边界检查位于 Bootstrap 架构测试，使用根目录 `mvn clean verify`。工程骨架检查不代表 AI 业务能力已实现。
