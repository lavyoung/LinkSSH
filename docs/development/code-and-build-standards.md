# LinkSSH 代码与构建规范

## 1. 适用范围

本文档约束 LinkSSH 后端工程的代码风格、依赖管理、模块边界、测试和构建流程。

- `PROJECT_PLAN.md` 说明项目范围和迭代目标。
- `docs/adr` 记录重要架构决策及其原因。
- 本文档说明日常开发必须遵守的工程规则。

### 1.1 文档职责与维护

- 根 README 提供项目介绍、工程导航、构建运行入口与主要限制；模块 README 说明
  当前职责、公开契约、目录、依赖、配置、验证方式及禁止事项。
- 打包 README 维护可执行步骤、输入要求、制品路径与交付限制，不累积每次打包记录。
- README 不记录谁手写了什么、对话过程、教程小步、逐轮测试数量或临时提交状态。
  实现变化时改写对应说明，删除失效表述，不在文末追加互相矛盾的历史。
- 范围、里程碑、进度和完成定义只在 `PROJECT_PLAN.md` 维护；架构选择进入 ADR，
  验收和诊断证据进入 `docs/development` 对应专题，README 通过链接引用。
- 必须区分已实现能力、已批准但未实现的设计及待验证边界；不把依赖声明、编译、
  模拟测试或某个平台成功写成整条业务链路或跨平台能力已完成。

## 2. 技术和文件基线

功能开发必须能对应 PROJECT_PLAN.md 的当前验收目标。新增类型、抽象或基础组件前，
先说明哪条当前验收无法由 JDK、框架、已有依赖或同模块代码完成；没有当前调用方和
验收场景就不创建。先交付可验证的业务闭环，再根据实测问题扩展，不以教程小步或
预想的未来需求不断增加前置机制。首版继续使用 WebSocket，按 ADR-0018 收拢实现职责，
不把“简化”擅自解释为替换或推迟用户已经确定的技术与功能。

- 使用 JDK 21 编译和运行。
- 使用 Maven 3.9 或更高版本。
- 源码、配置和文档统一使用 UTF-8。
- Java、XML、YAML、JSON 和 Markdown 使用 LF 行尾。
- PowerShell、Batch 和 CMD 脚本使用 CRLF 行尾。
- Java 和 XML 使用 4 个空格缩进。
- YAML 和 JSON 使用 2 个空格缩进。
- 所有文本文件保留文件末尾换行并清理无意义的行尾空格。

根目录 `.editorconfig` 和 `.gitattributes` 是格式与行尾规则的机器可读来源。

## 3. Maven 规范

- 所有后端模块继承根项目 `com.lavyoung.ai:linkssh`。
- 项目版本只通过根 POM 的 `${revision}` 管理。
- 内部模块依赖使用 `${project.version}`，由 Flatten Maven Plugin 解析发布 POM。
- 框架依赖优先使用 BOM 统一管理版本。
- 公共依赖和插件版本只在根 POM 管理，子模块不得随意覆盖。
- 依赖只添加到真实使用它的模块，不得为了方便加入所有模块。
- 同一 POM 中不得重复声明相同坐标的依赖。

Maven Enforcer 自动检查：

- JDK 必须为 21。
- Maven 必须为 3.9 或更高版本。
- POM 不得重复声明相同版本坐标的依赖。

## 4. 模块和包结构

Maven 模块按限界上下文纵向划分。业务模块的推荐结构为：

```text
com.lavyoung.ai.linkssh.<context>
├─ public API and events
└─ internal
   ├─ application
   ├─ domain
   └─ infrastructure
```

- 模块根包只放公开 API、公开事件和模块元数据。
- 实现代码放在模块自己的 `internal` 包下。
- 其他模块禁止引用该模块的 `internal` 包。
- 模块允许依赖通过根包 `package-info.java` 的 `@ApplicationModule` 声明。
- 禁止创建全局巨型 `domain`、`application` 或 `infrastructure` Maven 模块。
- 不为尚不存在的职责提前创建空层、空端口或空接口。

新增、拆分、合并模块或改变依赖方向前，必须先更新规划并记录 ADR。

## 5. DDD 与依赖方向

- Domain 不依赖 Spring、数据库、SSH、AI SDK、HTTP 或桌面框架。
- Application 负责用例和事务编排，不承载核心领域规则。
- Infrastructure 实现内层定义的端口，不能把技术类型泄漏到内层。
- Controller 只做协议适配并调用应用用例，不能直接访问 Repository。
- Agent 不直接访问 Host、凭据或 SSH Client。
- 模型生成的命令必须经过 Governance，再交给 Execution。
- Audit 记录已经发生的事实，不参与主业务决策。
- Shared Kernel 只容纳少量稳定类型，禁止演变为 `common` 或 `utils` 大杂烩。

Spring Modulith 和 ArchUnit 在 `mvn verify` 中自动检查可以机械验证的规则。

## 6. Java 编码规范

- 包名全部小写，类型使用 UpperCamelCase，成员使用 lowerCamelCase。
- 常量和枚举项使用 UPPER_SNAKE_CASE。
- 使用业务语言命名，避免含义模糊的 `Manager`、`Helper`、`Common` 和 `Utils`。
- Command、Query、Result 等不可变数据载体优先使用 `record`。
- 有生命周期和业务行为的对象使用实体或聚合，不强行使用 `record`。
- 纯依赖注入构造器可以使用 Lombok `@RequiredArgsConstructor`，必需依赖字段标注
  `@NonNull` 保留非空检查；有转换、复制、资源初始化或领域不变量时保留显式构造器。
- Lombok 版本由根继承的 Spring Boot 统一管理，根编译配置显式声明注解处理器，
  使用模块按需声明 `provided` 依赖；生成构造器的业务意图和参数约束在类型及字段
  Javadoc 中说明。凭据材料不使用自动生成的 `toString`、`@Data` 或 `@Builder`。
- 正常语义下可能没有结果时返回 `Optional<T>`，但不将 Optional 用作字段或参数。
- 集合返回空集合而不是 `null`，公开集合优先不可变。
- 时间类型使用 `java.time`，不新增 `Date` 或 `SimpleDateFormat`。
- 领域事件使用过去式，表达已经发生的事实。
- 公开类型和核心公共方法编写 Javadoc，项目版本沿革使用 `@since`。
- 新增 Java 文件的顶层类型（类、接口、枚举和 record）必须在类型 Javadoc 中填写
  `@author` 和 `@version`，生产代码、测试代码及教程示例遵守同一规则。
  作者沿用项目约定，`@version` 表达类型版本；`@since` 可以保留，不能替代版本标签。
- 禁止使用 Java `var`，局部变量、普通/增强 for 循环、try-with-resources 及显式声明的
  Lambda 参数均须使用准确的类型和泛型。Lambda 可以使用不带类型的参数写法，
  不得用 `Object`、原始泛型或无必要的强制转换掩盖类型。新增及当前修改范围内执行，
  既有代码随相关步骤调整，不进行与任务无关的全仓替换。
- 不在日志、异常、Trace 或审计正文中输出密码、私钥、Token 或凭据正文。

新增类型的 Javadoc 标签示例：

```java
/**
 * 编排人工终端的生命周期。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 * @since 0.1.0
 */
```

新增实现先检查 JDK、Spring 和现有依赖。同一状态与生命周期优先由一个所有者
管理；私有方法、内部类型足以表达时，不为教程小步机械创建独立生产组件。
独立类型须有真实外部边界、独立变化原因或明确业务含义。复用不跨越权限、事务
及资源所有权边界。具体终端收拢见 ADR-0017。

## 7. 测试规范

- 领域规则使用快速、确定性的纯单元测试。
- Application 测试验证用例编排和端口协作。
- Infrastructure 和协议适配器使用集成测试。
- 修复缺陷时应先增加能够复现问题的测试。
- 测试不得依赖执行顺序、真实外部服务或开发者本机私有配置。
- Spring 上下文由 `LinkSshApplicationTest` 验证。
- 模块模型由 `ModularityTest` 验证。
- 分层和安全依赖由 `ArchitectureTest` 验证。

最小相关验证：

```powershell
mvn -pl <module> -am test
```

完整验收：

```powershell
mvn clean verify
```

提交或交付前必须执行完整验收命令。

## 8. 配置与安全

- 通用且非敏感的默认配置可以提交到 `application.yml`。
- 环境差异通过 Profile、环境变量或不入库的本地配置提供。
- 禁止提交 `.env`、密码、私钥、Token、模型密钥或真实生产凭据。
- SSH 必须校验主机密钥或指纹，不能默认忽略校验。
- 日志、错误响应和审计记录必须对敏感字段脱敏。

## 9. 完成定义

一项变更只有同时满足以下条件才算完成：

1. 代码能够在 JDK 21 下编译。
2. `mvn clean verify` 通过。
3. 没有违反模块、分层或安全依赖规则。
4. 新增行为具有与风险匹配的测试。
5. 没有提交密钥、构建产物或本地配置。
6. README、项目规划或 ADR 已根据影响同步更新。
