# ADR-0013：统一使用官方 MINA SSH 网络传输

- 状态：Accepted
- 日期：2026-12-14
- 决策者：LinkSSH Maintainers
- 关系：补充 ADR-0003 的 I/O 后端选择，遵守 ADR-0005、ADR-0010 的双部署交付边界

## 背景

用户要求手把手修复 Windows NIO2 后台执行器关闭竞争，并明确要求为未来 macOS
适配留好边界。该异常已通过无 SSH 握手的监听器复现，详见
[诊断记录](../development/mina-nio2-shutdown-diagnosis.md)。

直接维护 NoCloseExecutor、IOCP 内部类或 NIO2 工厂源码副本会增加生命周期与
平台维护风险。官方 SSHD 提供独立 MINA 和 Netty I/O 后端，可以保留同一 SSH
协议库、主机密钥校验和应用端口。

本决策选择技术方向，实施继续遵循教程手写模式；Accepted 不代表生产代码已经
切换，也不代表 macOS 已经过实机验收。当前实现进度由 PROJECT_PLAN.md 记录。

## 决策

1. 保留 org.apache.sshd:sshd-core:2.20.0，增加相同版本的 sshd-mina。
   mina-core 固定为该版本上游默认且本轮验证的 2.0.31。新增版本与依赖统一进入
   根 POM，Execution 只声明使用的 sshd-mina，不直接声明未使用的 mina-core API。
2. 在 Execution 的 internal.infrastructure.ssh 内用包内 SshIoTransport.newFactory
   统一返回独立的 MinaServiceFactoryFactory。生产客户端和所有测试服务器都在
   start 前显式设置，不依赖 ServiceLoader 候选顺序，不增加按 OS 切换后端的分支。
3. 每次调用创建新的工厂提供者。底层网络资源归 SSHD 客户端/服务器所有者负责
   关闭，不共享可变 I/O 工厂和执行器，不改变现有 Shell 协议关闭策略。
4. MINA/SSHD 类型仍限于 Execution 基础设施和对应测试，不进入公开 API、Domain、
   Agent、Controller 或桌面。主机密钥验证、认证、超时和凭据处理保持原有契约。
5. Windows、macOS Intel 和 macOS Apple Silicon 使用同一份 Java 传输配置。
   OS 专用 Runtime、SQLite/JNA 本地库与桌面安装包在对应平台/架构构建，不能把
   Windows Runtime 拷贝进 macOS 制品。macOS Keychain 等凭据适配仍按原平台计划实施。
6. 一体包通过后端正常依赖打包携带传输 JAR；纯客户端包继续排除整个 Java 后端
   和 Runtime。此决策不改交付类型、远程地址规则或前后端分离能力。

## 验证与当前证据

选型阶段在忽略目录中的参考实现验证，当时未修改仓库生产 POM、客户端或测试入口：

- Java 21.0.4、Windows：显式 MINA 服务端启停五百轮，未观察到后台异常。
- 生产安全客户端工厂和两个实际集成测试夹具切换到 MINA 后，十二项 SSH 回环
  检查通过，后台异常为零；包括认证失败、指纹拒绝、重连、关闭、终端输入输出、
  尺寸调整、远端释放和父连接复用。
- 按当前 prepare-bundled.mjs 的模块清单创建精简 Runtime，上述十二项再运行通过。
- 新增 sshd-mina、mina-core 两个 JAR 合计 728511 字节；未发现随包 DLL、SO 或
  dylib。静态模块分析结果被 java.se 覆盖；忽略了未解析的可选依赖，不能因此
  推断全部可选功能或其他平台都已经验证。
- macOS Intel/Apple Silicon：当前环境没有实机，仍为待验收。至少需要执行
  核心 SSH 回环、重复启动关闭、精简 Runtime 加载和对应桌面包启动检查。

正式实施后还须验证所有客户端/测试服务器均显式选取同一提供者，防止只更换
classpath 后意外依赖自动发现。运行 Execution、ArchUnit、Modulith 和全量构建，
检查依赖树、消费 POM 与两种交付隔离；打包配置若有变化，另按交付约束验证。

## 代价与边界

增加约 0.7 MiB 的两个直接相关 JAR 及其版本维护，网络 I/O 实现变化需要真实
协议和资源关闭验证。现有 Windows 证据支持绕开已复现的 NIO2 路径，不等于
修复了上游 NIO2 实现，也不保证任何平台或负载下不存在其他生命周期问题。

## 备选方案

- 等待上游修复或升级：2.20.1 对应 NIO2 工厂仍使用 NoCloseExecutor，不能只靠
  升级版本号推断问题消失；后续有明确修复后再做同等复现和回归。
- 官方 Netty 后端：可行，但当前 MINA 后端已在目标场景验证，暂不引入另一个
  传输配置和依赖评估范围。未来有性能或维护证据时重新评估。
- 自定义 NIO2/执行器补丁：需自行承担回调排空、线程终止与跨平台兼容，当前不选。
- 复用测试服务器、固定 sleep、全局未捕获异常处理器：前者仅减少触发次数，后两者
  隐藏或改变故障表现，不能替代传输生命周期修复。

## 重新评估条件

上游给出明确 NIO2 修复、MINA 出现维护或兼容问题、macOS 实机回归失败，或
有实测性能/资源证据要求更换后端时，更新决策并重新验证客户端及测试服务器。

## 参考

- [SSHD 2.20.0 官方后端说明](https://github.com/apache/mina-sshd/blob/sshd-2.20.0/README.md)
- [官方 MINA 工厂提供者](https://github.com/apache/mina-sshd/blob/sshd-2.20.0/sshd-mina/src/main/java/org/apache/sshd/mina/MinaServiceFactoryFactory.java)
- [SSHD 2.20.1 NIO2 工厂](https://github.com/apache/mina-sshd/blob/sshd-2.20.1/sshd-core/src/main/java/org/apache/sshd/common/io/nio2/Nio2ServiceFactory.java)
