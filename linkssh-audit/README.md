# LinkSSH Audit

`linkssh-audit` 是操作审计和执行追踪的所属上下文，规划记录操作事实、命令轨迹、Agent 工具调用及治理审批结果。现有工程仅提供模块边界声明，尚无公开审计
API、事件消费、持久化或查询实现，范围见[项目规划](../PROJECT_PLAN.md)。

## 公开边界与目录

根包为 `com.lavyoung.ai.linkssh.audit`，`package-info.java` 声明模块元数据。公开事件与查询契约随实际用例加入根包，实现放在
`internal`。不得为未实现的职责预建空目录。

## 依赖与职责

仅依赖 Shared Kernel 的公开类型。实际消费其他模块事件时，先明确契约与依赖方向。审计优先订阅已经发生的事实，不参与风险判断、授权或其他上下文的状态修改，不调用
SSH Client 或模型。

审计失败的处置由应用用例或系统装配按操作风险决定；审计模块不承担主业务决策，也不成为其他业务模块的必需上游依赖。诊断日志不等同于审计事实，不能替代审计持久化。

## 数据约束

记录须具有稳定标识和明确时间戳，已发生事实原则上不可修改。密码、私钥、令牌、凭据正文不得进入审计内容；errorId
可用于关联诊断，不能作为唯一审计凭证。完整日志与异常设计见 [ADR-0007](../docs/adr/0007-error-handling-and-operational-logging.md)
，该 ADR 仍为 Proposed，不能视为已交付实现。

## 验证

在仓库根目录执行：

```powershell
mvn -pl linkssh-audit -am test
```

完整模块边界检查使用根目录 `mvn clean verify`。工程骨架验证不能替代未来事件、审计存储与失败策略验收。
