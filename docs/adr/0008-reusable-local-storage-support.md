# ADR-0008：提取可复用的本地文件安全与目录锁模块

- 状态：Accepted
- 日期：2026-12-16
- 决策者：LinkSSH Maintainers

## 背景

Bootstrap 的 LinkSshCredentialDirectory 与 Execution 的 AesGcmCredentialFileStore
都构造 ACL、检查目录类型及访问权限。前者还包含文件锁生命周期，后者提供 POSIX
支持。两份权限实现容易在后续修改中产生差异，已形成两个实际调用方的复用需求。

## 决策

新增同仓库技术模块 `linkssh-local-storage`，包名为
`com.lavyoung.ai.linkssh.localstorage`，由以下两个具体类型提供最小公开 API。

| 类型 | 职责 |
|---|---|
| OwnerOnlyFileAccess | 构造所有者专用文件属性、创建及校验受限目录、创建受限临时文件 |
| ExclusiveDirectoryLock | 取得固定锁文件的独占锁、持有与释放通道资源 |

模块不依赖其他 LinkSSH 模块。业务模块仅允许 Infrastructure 使用该模块，Bootstrap
用于目录装配和资源生命周期。Domain、Application、Interfaces 不直接依赖此文件
技术 API。模块依赖方向为 Bootstrap → localstorage、Execution → localstorage。

该模块为技术支持模块，公开具体技术类位于根包，使用 Spring Modulith 元数据声明
`localstorage` 模块及空应用依赖。公开操作使用 JDK Path、FileAttribute、IOException
等技术类型，不引入 Spring Bean、凭据、加密、数据库或业务异常。

版本与主仓库共享 revision。根 POM 登记 Reactor 与 dependencyManagement，消费者
显式声明实际依赖，Execution 的 allowedDependencies 增加 localstorage。架构测试
验证技术 API 只被基础设施和组合根消费，ModularityTest 增加新模块识别断言。

OwnerOnlyFileAccess 集中维护 POSIX 目录 700、文件 600 及 Windows 所有者 ACL，
启动与操作前检查调用同一实现。新建目录显式设置当前用户为所有者，避免 Windows
进程默认所有者为 Administrators 组时无法通过自身校验；设置失败则初始化失败。
已有目录只验证，不自动修改其权限或所有者。类型检查拒绝
目录或文件末级符号链接。调用者仍负责选择可信应用父目录，权限与文件锁不能防御
同用户恶意进程或任意祖先目录并发替换。

ExclusiveDirectoryLock 在已经校验的目录内使用固定 `.writer.lock`。关闭释放文件
锁并保留锁文件，使用非阻塞 tryLock，同 JVM 重叠锁与其他进程占用均立即报告失败。
文件锁要求所有使用者
遵守同一协议，不将同一目录的锁扩展解释为所有本地数据目录都已经受保护。

目录所有权以当前用户标识解析，业务模块不自行识别 Windows/macOS/Linux 或读取
应用路径。底层能力判断使用文件系统属性视图，保持 POSIX 与 ACL 支持。

## 迁移顺序

1. 用户按教程创建完整技术模块并编译，助手补平台权限与锁行为测试。
2. Bootstrap 的 LinkSshCredentialDirectory 委托两个公开技术类，保留应用目录和
   Spring 生命周期职责，移除重复权限、类型检查和文件锁实现。
3. Execution 文件 Adapter 使用同一权限类校验目录和创建临时文件，在本上下文
   映射 IOException 等技术失败。保留每次操作前检查、同引用锁及故障恢复顺序。
4. 更新两个消费者的模块依赖与模块说明，执行原有权限、并发、故障恢复及架构测试。

迁移中保留旧的测试覆盖与对外用例行为。首步新模块通过不代表消费者迁移完成。

## 备选方案和成本

继续复制方法会增加双份规则维护成本。放入 shared-kernel 会混合技术与领域职责。
让 Bootstrap 访问 Execution internal 会破坏封装。基于两个实际调用方，接受一个
职责有限的技术模块及相应 Maven、Modulith、测试维护成本。

本模块只承载本地文件权限和目录锁。增加加密、日志、数据库或平台密钥链能力时
需重新评估职责，避免演进为通用工具集合。

## 验证

- 真实临时目录验证受限创建、权限不足拒绝、符号链接拒绝和临时文件权限。
- 验证同进程重复取锁、另一进程竞争、关闭后重新取锁及初始化失败的通道释放。
- 回归原有凭据文件并发、更新失败保留旧数据、部分删除失败和恢复测试。
- 运行 Spring Modulith、ArchUnit 和 `mvn clean verify`，检查 Flatten POM。
- Windows 与 POSIX 用例分别在支持对应属性模型的平台执行，明确记录跳过项。
