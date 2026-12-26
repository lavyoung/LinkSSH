# LinkSSH Governance

`linkssh-governance` 是远程操作风险分级、授权与人工审批的所属上下文。已提供公开值类型 `RiskLevel`
；执行意图、策略、审批及授权用例尚未实现。详细范围见[项目规划](../PROJECT_PLAN.md)。

## 公开 API 与目录

根包 `com.lavyoung.ai.linkssh.governance` 包含 `RiskLevel` 和模块声明。风险等级为
LOW、MEDIUM、HIGH、CRITICAL，使用明确严重程度值比较，不依赖枚举 ordinal。风险等级本身不决定是否允许执行或是否需要审批。

内部领域、应用和基础设施实现随真实用例进入 `internal`，不提前创建 ExecutionIntent、ExecutionPolicy、ApprovalRequest
等空模型。其他模块只能依赖根包公开契约。

## 依赖与约束

依赖 Shared Kernel；Spring Modulith API 仅用于模块元数据。领域规则不依赖 SSH、AI、数据库或 Web 框架，不反向依赖
Host、Execution 或 Agent。

模型命令必须在可信应用代码中重新授权，不能只依据风险枚举直接执行。高风险审批应绑定用户、主机、完整命令参数、工具版本与有效期，过期或目标变化后不得复用。治理结果不包含秘密正文，审计记录治理事实但不决定是否放行。

## 验证

在仓库根目录执行：

```powershell
mvn -pl linkssh-governance -am test
```

类型测试验证风险顺序和参数规则；完整模块边界使用根目录 `mvn clean verify`。审批与策略能力须在相应用例实现后单独验收。
