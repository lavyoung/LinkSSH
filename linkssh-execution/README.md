# LinkSSH Execution

> 本地桌面装配按 [ADR-0014](../docs/adr/0014-desktop-local-and-platform-assembly.md)
> 统一使用 `desktop-local`。`LocalCredentialConfiguration` 组合通用文件存储和
> 应用服务，`PlatformCredentialConfiguration` 集中选择原生 DEK Adapter。
> Windows 继续使用原有 Credential Manager 实现；未支持的平台明确失败。
> 这只是预留跨平台装配边界，尚未实现或验收 macOS Keychain。

## 模块职责

`linkssh-execution` 负责 SSH 执行上下文，包括：

- SSH 会话生命周期管理
- 命令执行编排
- 文件上传与下载
- 执行状态和结果管理
- 发布执行生命周期事件

## 模块边界

本模块：

- 不负责保存主机配置，通过 `linkssh-host` 的公开 API 获取主机连接信息
- 凭据正文由内部存储端口管理，Host 与 SQLite 只持有凭据引用
- 不自行决定命令风险，通过 `linkssh-governance` 的公开 API 请求风险判断和授权
- 不包含 AI 模型调用或提示词处理
- 不向 Agent 暴露底层 SSH Client
- 不在领域层依赖 Apache MINA SSHD、Spring 或数据库框架

## 公开 API

连接生命周期已接入可信调用者归属。`SshSessionManagement` 的连接命令、查询
和断开统一接收认证入口提供的 UUID；Controller 复用 `CallerSession`，不从业务
正文取得身份，也不保留无身份兼容重载。内部 `SshSessionOwnership` 在连接前
原子占位，连接中和已连接共同计额，底层资源清理成功后才释放归属。

重复标识或容量不足返回 `Busy`，HTTP 映射 `EXECUTION.SESSION_BUSY`。归属不符
不访问 SSH 资源端口；查询与不存在统一为空，断开为幂等无操作。显式断开使用
本次 `closeTimeout`；失败补偿和自然断连清理使用部署配置中的关闭预算。
单连接锁等待尚不计入底层关闭预算。自然断连在查询或显式关闭时清理，尚无
后台清扫。异常及 suppressed 原样向上传播，不提前丢失诊断原因。

本轮实际专项验证涵盖命令、连接编排、归属生命周期、真实回环连接装配、Boot
时长转换和 HTTP 入口。HTTP 回归通过真实本地认证过滤器验证身份覆盖及
no-store，缺失/无效身份返回 401，不进入用例。完整 Maven 验证通过，未修改
生产实现来适配测试。

交互终端已有 `SshTerminalId`、`SshTerminalSize`、可关闭并清零的
`SshTerminalData`、内聚 `SshTerminalManagement`、内部 `SshTerminalPort`
及包内 `SshTerminalRegistry`。终端标识独立于父 SSH 连接；尺寸表示字符列/行；
数据块上限 16 KiB。输出按字节位置确认消费，关闭返回副本不代表确认。注册表
包含打开中额度，原对象身份防止迟到结果移除新记录；网络关闭不占全局表锁。
归属/终端注册/数据块原有十六项回归通过。

当前手写块为单个 `SshTerminalApplicationService`：统一打开、读写、resize 和关闭，
通过已接入归属的父连接查询验证访问，再预留终端额度、调用内部端口打开并接管
句柄。私有流程复用身份查找与失败清理，只有资源关闭成功后才移除登记。应用层
不锁住通道等待输出，通道适配器须协调读写及关闭。隔离参考十二项检查已通过，
生产服务已写入，构造器关闭预算校验已恢复，实际十二项应用回归通过。
内部 `validation.DurationChecks` 已统一 Execution 八份文件的非空/正数时长校验，
删除三个私有重复方法；业务上限仍由原调用方维护，不允许其他模块访问此内部工具。
工具七项边界测试及完整 Maven 验证通过：共 709 项，零失败、3 项平台条件跳过，
包含实际回环 SSH、HTTP、Modulith 和 ArchUnit。新增类型均包含作者和版本信息，
本轮新增及修改代码未使用 var。
当前手写 `infrastructure.ssh.TerminalOutputBuffer`：固定环形容量，保留已交付但
未确认的字节；read 的 offset 确认消费，确认后清零，返回副本不自动消费。
容量满时生产者等待，确认或关闭唤醒，不静默丢弃；正常 EOF 先交付并确认尾部，
技术故障保留原异常。并发读取返回 READ_BUSY，等待和追加不包裹网络 I/O。
生产缓冲已写入，实际十五项专项及完整 Maven 724 项验证通过，零失败、三项平台
条件跳过，包含 Modulith/ArchUnit。size/startOffset/deliveredOffset 字段注释已修正。
既有 `ApacheMinaSshSessionAdapter.openShell` 已写入：在原 SessionSlot 内
检查父连接并打开带 PTY 的 MINA 通道，不重新登录、不暴露 SDK 到公共 API。
真实回环两项验证服务器收到指定 PTY 列/行和终端类型，以及父连接断开后客户端
子通道关闭和服务端测试 Shell 销毁；使用测试 Command，不执行系统命令。
全量 Maven 726 项零失败、三项平台条件跳过，包含模块架构验证。后续再包装为
SshTerminalPort.Channel 并接入读写与资源回收，不把通道打开当作前端终端已接通。
当前手写包内 `TerminalOutputPump`：单次 Runnable 借用 MINA 输出流和有界缓冲，
正常 EOF、I/O 故障及中断分别处理，不创建线程、不关闭借用资源；临时数组及时
清零。生产类已写入，八项实际回归及泵/缓冲合计二十三项专项通过；完整构建
734 项零断言失败、三项平台条件跳过，架构检查通过。全量运行时既有 MINA
会话集成测试出现关闭阶段后台 Executor 异常，尚待定位，不能视为日志全部正常。
当前手写包内 `TerminalOutputSession`，成功构造后接管 MINA 输出流、确认缓冲和
虚拟线程。关闭先解除缓冲背压，再关闭源流唤醒读取，最后中断并按剩余预算等待；
不关闭父连接，构造失败的源流/通道仍由调用方清理。该预算不能强制打断任意
InputStream.close，使用范围限于 MINA 本地管道流。参考代码 Java 21 编译及
三项实际 MINA 管道检查通过，覆盖尾部 EOF、空读取与满缓冲关闭后的任务退出；
生产包装已写入，剩余预算手写错误已修正，新增八项正式测试通过。覆盖实际管道
EOF/阻塞关闭、重复关闭、参数边界、故障原因保留、剩余预算等待及超时后再次
清理；输出包装/泵/缓冲专项共 31 项通过，Execution 及依赖测试通过，全量
clean verify 共 742 项、零断言失败/错误、三项平台条件跳过，含架构验证。
全量再次出现既有 MINA 后台关闭异常，仍需单独定位。后续完整通道包装再与
SessionSlot 协调输入、尺寸调整及关闭。
当前手写 `TerminalInputWriter`，借用同步输入流，每个 Shell 最多一个虚拟线程
执行写入，忙时不排队。输入副本由工作任务清零；超时/故障/中断后先停止并中断
任务，再关闭本 Shell 并使用独立预算回收线程，保留原故障和清理失败，不重放输入。
该等待预算不强制打断 SDK 同步关闭。普通 close 只回收任务，完整通道所有者负责
Shell 及输出资源关闭。生产写入器已写入，新增九项 SDK/流替身正式测试通过，
与既有时长测试合计 16 项通过；Execution 及依赖测试通过，全量 clean verify
共 751 项、零断言失败/错误、三项平台条件跳过。模块测试再次出现既有 MINA
后台关闭异常，未修复。共享 DurationChecks.positiveNanos 的参数名称契约和三个
输入调用点已同步，新增六项转换边界测试通过；时长十三项与输入九项合计二十二项
通过。全量 clean verify 更新为 757 项、零断言失败/错误、三项平台跳过，含架构
验证；既有 MINA 后台关闭异常仍待定位。两个输出类已改用共享转换，缓冲 read
的 started 遗漏已修正，五个终端/时长专项 53 项通过，本轮全量 clean verify
757 项零断言失败/错误、三项平台跳过，含架构验证；本轮未复现后台关闭异常。
当前手写包内 `ApacheMinaTerminalChannel`，实现内部 Channel 端口并组合输入、
输出和 Shell 关闭。尺寸请求复用 sendWindowChange，预算约束本地锁等待及提交前
检查，返回不代表服务器确认，也不能强制打断 SDK 同步提交。关闭各阶段共享剩余
等待预算，保留故障与中断并继续其他资源清理，不关闭父 SSH 连接。
通道关闭期间输入检查和共享 TerminalShellClose 已写入。主动关闭与输入失败
清理统一先 close (false)，按剩余预算等待，失败或超时才强制关闭并保留诊断。
三项真实 MINA 回环、十八项输入/组合测试及新增九项共享关闭边界测试全部通过，
确认远端 Shell 释放且父连接仍可复用，正常退出尾部继续按确认位置读取。
Execution 及依赖测试通过；全量 clean verify 共 778 项、零断言失败/错误、
三项平台跳过，含架构验证。既有后台异常已通过无 SSH 握手的监听器复现，定位为
Windows NIO2 完成通知与 MINA NoCloseExecutor 关闭竞争，详见
[诊断记录与最小复现](../docs/development/mina-nio2-shutdown-diagnosis.md)。
修复按 [ADR-0013](../docs/adr/0013-cross-platform-ssh-io-transport.md) 统一采用官方
MINA 传输，Windows/macOS 共享配置；参考五百轮启停、十二项真实回环和 Windows
精简 Runtime 参考验证通过。用户已写入生产依赖、统一工厂及客户端入口，六处测试
服务器同步显式选取 MINA；三十一项专项和全量 Maven 共 779 项通过，零失败/错误、
三项平台跳过，报告未检出既有后台关闭异常栈。十份消费 POM 的 revision 已解析，
后端 JAR 包含 sshd-mina 2.20.0 和 mina-core 2.0.31；macOS 实机与交付验收待完成。
父连接断开回收、正常退出尾部消费及模块停止清理已完成接线和验证。
终端端口及生命周期组件已实现，并通过后续 Spring 装配验证。
Shell/PTY 端口及生命周期已装配，xterm.js 传输尚未实现，桌面尚不具备终端命令交互能力。

用户已手写 `ApacheMinaTerminalAdapter` 的打开与失败补偿：复用已有会话适配器
打开 Shell，由 `ApacheMinaTerminalChannel` 接管成功通道，构造失败复用
`TerminalShellClose`，保留原故障及 suppressed；缓冲容量校验集中在
`TerminalOutputBuffer.requireCapacity`。新增十七项测试及包含真实端口打开的
五十三项专项曾通过；随后模块回归暴露共享关闭等待中的中断丢失。
已核对实际 SDK 源码：`awaitUninterruptibly` 捕获中断后不恢复标记，真实
`DefaultCloseFuture` 的预先中断及等待中中断用例曾复现失败。用户已修复
`TerminalShellClose.awaitOrForce`：改用可中断等待、记录中断、按剩余预算继续必要
清理并最终恢复标记；外层 catch 已补充 IOException，确保超时及 I/O 故障执行强制
清理。五十六项专项、Execution 及依赖测试、全量 clean verify 均通过；全量 799 项，
零失败/错误、三项平台跳过，包含十五项 ArchUnit 和两项 Modulith 检查。
用户已手写 `SshTerminalRegistry` 停止新预留、拒绝迟到登记，并提供活动登记的
不可变快照。快照不清空索引、不关闭通道；应用层后续在锁外清理，成功后移除登记。
新增十八项停止及并发测试与三十六项应用专项通过；本轮 Execution 392 项、
零失败/错误、两项平台跳过，依赖模块通过。本轮未重跑全量，799 项为上一轮记录。
用户已手写应用服务的无参 close：使用同一正数清理预算，在注册表锁外逐个
关闭通道，失败后继续清理其他资源，保留诊断与中断，关闭成功才移除原登记。
新增十项关闭测试、四十六项应用专项通过；Execution 402 项零失败/错误、两项平台
跳过，依赖模块通过；本轮全量 clean verify 共 827 项、零失败/错误、三项平台跳过，
含十五项 ArchUnit 与两项 Modulith。当时的协调测试确认 close 返回时 open 仍可能等待底层，
随后迟到候选由打开调用补偿，因此继续接入打开操作收尾等待。
用户已手写 awaitOpenings 有界等待及 release 后 notifyAll，等待条件已修正为严格
大于。六项等待及五十二项应用专项通过，本轮 Execution 408 项、零失败/错误、
两项平台跳过，依赖模块通过；本轮未重跑全量，827 项为上轮记录。
用户已在应用 close 中接入等待，使用同一次剩余预算；中断后继续有界清理并
恢复标记，超时明确报告失败，两阶段复用异常合并方法。已替换旧协调测试，验证
迟到通道补偿结束后 close 才返回、等待中断后的清理与标记恢复、预算耗尽后明确
失败及迟到补偿；五十四项应用专项通过。
本轮 Execution 410 项、零失败/错误、两项平台跳过，依赖模块通过；全量 clean
verify 共 835 项、零失败/错误、三项平台跳过，含十五项 ArchUnit 与两项 Modulith。
用户已将停止过程中登记被拒绝的打开操作映射为 SESSION_NOT_AVAILABLE：先
完成候选清理，再返回正常拒绝；清理技术故障仍保留并传播，不伪报资源已释放。
并发测试已改为断言正常拒绝，新增打开期间父连接断开及拒绝清理失败时保留
原始异常、已登记通道可重试清理的验证；五十六项应用专项及 Execution 412 项通过，
零失败/错误、两项平台跳过，依赖模块通过。本轮未重跑全量，835 项为上轮记录。
下一步接入父连接关闭后的终端资源回收；正常 Shell 退出与父连接终止须分别处理，
不能因统一监听通道关闭而提前丢弃正常退出后的未确认尾部输出。
用户已为通道增加专用 ReentrantLock，锁等待及实际清理共用同次预算，等待中
记录中断并最终恢复。原竞争关闭测试已通过，新增等待锁中断后继续清理及恢复
标记测试通过；四十三项专项（含三项真实回环）及 Execution 414 项回归通过，
零失败/错误、两项平台跳过，依赖模块通过；本轮未重跑全量。
父连接监听仍未接入：须监听实际 ClientSession 的关闭，网络回调只提交清理，
由适配器持有任务结果并在停止时等待；不得创建未跟踪的后台任务或吞掉清理失败。
正常 Shell 退出后的尾部输出规则保持独立，不把 Shell 关闭一律当作父连接终止。

当前教程为 `TerminalParentCloseWatcher`：显式 start 监听实际 ClientSession；每个
组件最多启动一次虚拟线程调用既有 Channel.close，清理结果及启动失败保留在
CompletableFuture。detachAndAwait 先阻止新提交并解绑，再在同次预算内等待结果
和线程退出；等待方中断或超时不取消已运行的必要清理。拥有者先登记组件再 start，
主动关闭时负责关闭原通道并调用 detachAndAwait 观察任务结果。主体已手写，真实
DefaultCloseFuture 驱动的二十一项组件测试通过，覆盖已关闭父连接、重复通知、
解绑竞争、等待超时后重等、调用者与后台中断区分、原异常传播和防止自等待。
本轮 Execution 435 项、零失败/错误、两项平台跳过，依赖模块通过，未重跑全量。
类型声明已收敛为同包 final class，用户已完成三个文件接线：Watcher
提供 isCleanupThread；终端句柄保存监听器后 start，公开 close 先完成原有有界
资源清理，再在清理锁外解绑并等待任务；后台清理线程跳过等待自身。适配器绑定
Shell 的实际 ClientSession，绑定失败回收整个终端，交付前检查父连接状态。
六十项专项（含五项真实 SSH 回环）通过：满输出缓冲在父连接关闭后释放、监听
绑定失败补偿、后台清理失败由前台观察、前台关闭与后台清理竞争无自等待；真实
断开及同标识重连回收旧终端，新连接仍可回显；正常 Shell 退出后尾部保留至确认。
Execution 及依赖回归通过；全量 clean verify 共 868 项、零失败/错误、三项平台
跳过，含十五项 ArchUnit 与两项 Modulith，十份消费 POM 无未解析 revision。
父连接回收及 Spring 生命周期装配已通过当前验收，终端 Bean 已注册；以上测试
通过不代表桌面终端输入输出链路已经接通。

用户已写入 `SshTerminalConfiguration`：沿用现有 desktop-local Profile，
注册终端端口与具体类型的 SshTerminalApplicationService，显式指定 destroyMethod
为 close。通过参数依赖保证终端应用服务先于 SSH 会话适配器销毁，后者再先于凭据
解析器释放；不以配置类扫描顺序代替依赖关系。Bootstrap application.yml 提供
linkssh.ssh.terminal 下的 max-terminals=32、output-buffer-bytes=65536 和
timeouts.close=5s，关闭预算与父会话参数分开维护；32 个确认缓冲合计最多 2 MiB，
不代表整个 SSH 子系统的总内存上限。二十二项装配专项已通过，包含配置启用范围、
单例与依赖关系、容量及清理预算非法值、真实 YAML 的 Boot 时长转换，以及真实
SSH 终端在 Spring 上下文关闭时先于父连接释放的验证。远程服务及 macOS 凭据
适配的启用范围仍按各自部署计划处理，本步不增加部署模式切换。

本轮 Execution 及依赖回归通过；全量 clean verify 共 880 项，零失败/错误、三项
平台跳过，包含十五项 ArchUnit 与两项 Modulith，十份消费 POM 无未解析 revision。
项目规划 F 后端交互终端完成当前验收；下一步为 G 的 WebSocket/HTTP 轮询比较与
ADR，随后实现终端传输和 xterm.js 对接，第一章真实交互验收仍待完成。

新增 `SshCredentialManagement` 提供密码保存和受控删除：由后端生成引用，复用既有
加密存储，不返回秘密正文、不关联主机。调用方清理原数组，应用用例关闭内部
材料，存储异常原样传播且不自动重试；Windows Profile 已装配该门面。
configurePassword 已编排保存与 Host 关联：已知拒绝补偿本次新引用，关联结果未知
不自动删除或重试，补偿失败保留 cause。13 个纯应用测试和一个真实 Windows
装配测试通过，HTTP 密码入口和真实登录链路仍未交付。

当前公开契约放置在：

```text
com.lavyoung.ai.linkssh.execution
```

已定义：

- `SshSessionId`：一次独立 SSH 会话的稳定标识
- `SshSessionStatus`：连接、断开和失败等会话生命周期状态
- `SshConnectionResult`：互斥表达连接成功、失败、仍需配置或占位拒绝的密封结果
- `SshConnectionFailure`：隔离底层客户端异常的稳定失败分类
- `SshSessionManagement`：连接、断开与状态查询公开应用门面，ConnectCommand 包含
  可信调用者 UUID、主机及连接标识和正数超时，主机不存在返回空结果，不发起网络连接

`SshSessionApplicationService` 调用 HostManagement.prepareConnection；Ready 才委托
内部 SshSessionPort，Pending 返回 ConfigurationRequired 及缺失条件，不发起网络
连接、不解析凭据、不注册会话。主机不存在仍返回空结果。服务不访问 Host internal，
不从列表/详情 DTO 拼装连接目标，不以数据库事务包裹网络等待。
服务显式构造其私有归属表，校验依赖、容量和清理预算。真实回环测试覆盖
认证及 Spring 容器关闭后的会话释放；普通 Spring 夹具显式提供 ISO Duration
转换，Bootstrap 中另用真实 SpringApplication 验证 application.yml 的 5s 配置。

SSH 客户端出站端口 `SshSessionPort` 位于内部应用层，只负责连接、断开和
状态查询，不属于其他模块可以直接调用的公开 API。

首次信任使用内部 `SshHostKeyProbePort` 和 `ApacheMinaHostKeyProbeAdapter` 观察
服务器公钥；观察结果不代表信任，尚未装配到 HTTP。用户已修正等待单位，
三个端口测试和三个回环集成测试全部通过，覆盖公钥读取且不认证、连接关闭、
容量拒绝、中断传播及静默对端等待上限。Execution 回归 202 项，零失败，两项
POSIX 条件跳过。

内部 `HostKeyConfirmationRegistry` 已由用户手写，暂存有界、限时的公钥观察结果，
绑定受控调用者会话和主机，提供单次消费。用户已修正碰撞检查并删除无用导入，
九个专项测试及 17 项 Modulith/ArchUnit 检查全部通过。该记录不持久化，
不自行建立信任，后续应用用例再核对当前配置并通过 Host 公开 API 保存。

公开 `SshHostKeyManagement` 已由用户完成，收拢探测和确认契约，公开层使用项目
自有的命令与结果；探测故障保留内部 cause，不序列化异常链。六项契约测试通过。
`SshHostKeyApplicationService` 已由用户实现，编排探测前后快照检查、确认标识
签发与消费及 Host 信任保存。18 项应用专项测试通过，覆盖失败传播、并发消费、
保存失败不重试、中断及日志标识脱敏；Execution 回归 235 项、零失败、两项条件
跳过，17 项架构检查通过。测试使用 Host/Probe 替身，不代表真实登录全链路验收。

`internal.infrastructure.ssh.SshHostKeyConfiguration` 已由用户完成，在
`desktop-local` Profile 下单例装配探测端口与信任门面。五个专项测试通过，验证
无需凭据解析器、Profile/依赖/单例、回环探测不认证和确认状态的容器生命周期。
Host 使用公开门面替身；受保护 HTTP 和前端尚未接入。受影响 Reactor 测试通过，
Execution 当前 240 项、两项条件跳过，Bootstrap 96 项通过。

`SshSessionConfiguration` 在 `desktop-local` Profile 下创建现有
`ApacheMinaSshSessionAdapter`，只注入 `SshCredentialResolverPort`，由 Spring
调用 start/close。配置测试验证未启用时不装配、缺少解析器时启动失败、客户端先于
可关闭解析器销毁，以及关闭容器后真实回环 SSH 会话释放、状态清空和拒绝新连接。
该测试使用合成解析器，不代表系统密钥链、SQLite 与 SSH 全链路已经联通。

凭据解析同样位于内部应用层：`SshCredentialResolverPort` 只接受 Host 上下文
提供的 `CredentialReference`，并返回短生命周期的 `SshCredentialMaterial`。
密码、私钥和口令使用可清除数组承载，调用方必须通过 try-with-resources 在
认证结束后立即清理；凭据正文不得进入公开 API、日志、异常或会话缓存。

凭据管理通过 `SshCredentialStorePort` 扩展保存、替换和删除能力。SSH 会话只
依赖 `SshCredentialResolverPort`，不能获得凭据修改权限。桌面本地 Adapter 为
每个 `CredentialReference` 生成独立的 32 字节 DEK，由操作系统密钥链保存 DEK，
并用 AES-256-GCM 加密版本化凭据文件；服务端则实现独立的 Vault Adapter。Host
聚合和 SQLite 只保存 `CredentialReference`，不保存凭据正文、密文、密钥、文件
路径或文件格式版本。

本地实现内部由 `AesGcmCredentialFileStore` 组合平台专用的
`CredentialEncryptionKeyStore`。后者是 Infrastructure 内部协作者，不是新的
应用端口，也不对其他模块公开。凭据目录由 Bootstrap 组合根注入，Execution
不得自行读取平台路径或判断部署模式。详细格式、失败策略和平台边界见
[ADR-0006](../docs/adr/0006-platform-native-credential-storage.md)。

当前在 `internal.infrastructure.credential` 已实现正文编码器
`CredentialPayloadCodec` 和加密文件编码器 `CredentialFileCodec`，并定义内部
`CredentialEncryptionKeyStore` 契约。正文字符字段使用大端序的 Java char，密码
与口令上限为 16,384 个 char，私钥上限为 1 MiB。首版文件使用 4 字节 `LSHC`
标识、1 字节版本、1 字节类型、1 字节 nonce 长度和 12 字节 nonce，后接密文与
16 字节 GCM 标签。AAD 绑定标识、版本、类型和 UUID 的 16 字节表示。

确认凭据不存在时解析端口返回空结果，存储不可用或文件损坏时通过
`CredentialStoreUnavailableException` 报告固定顶层消息，并通过 `CredentialStoreFailure`
区分权限、密钥缺失、格式、认证、I/O、原子移动等失败。保留原有异常类型以兼容端口
调用方，内部 cause 和 suppressed 关系用于诊断，协议适配器必须映射为安全错误响应。

`AesGcmCredentialFileStore` 已组合文件读写、同引用分段锁和原子替换。初始化、保存、
更新和删除成功记录 INFO，读取记录 DEBUG，失败在操作边界统一记录 ERROR。失败日志
包含操作、阶段、凭据 UUID、原因码和耗时，异常栈副本只保留类型及代码位置，消息和
文件名被替换。原始异常链不得直接输出到普通日志或返回客户端。

存储专项测试使用真实临时目录与测试密钥适配器，验证 Windows 上的基本操作、更新
复用 DEK、部分删除失败重试、原子移动失败后的孤立 DEK 复用，以及清理异常保留。
文件存储专项测试已扩展到 27 个用例。通过门闩控制重叠执行，并检查竞争线程确实
阻塞于持锁线程，验证同引用保存/解析/删除的串行化及不同锁分段的独立推进。
在真实临时目录上注入临时文件创建、部分写入、刷盘和原子移动失败，验证旧文件和
DEK 保持不变、临时文件清理及后续恢复。测试还覆盖密钥创建前后报错、已有密文缺失
DEK 时拒绝覆盖，以及文件删除失败时保留 DEK 并允许重试。

Windows 上该专项 25 个通过，2 个 POSIX 权限用例按平台条件跳过。初始化、保存、
解析和删除在目录 ACL 变宽后均拒绝访问，保留原密文和 DEK，并保留失败 cause 与
脱敏日志。目录权限和受限临时文件创建已委托 local-storage；Bootstrap 持有该
凭据目录的独占锁，每次凭据文件操作仍重新验证目录。

`WindowsCredentialConfigurationIntegrationTest` 验证真实 Windows 密钥链和加密
文件的 Spring 装配，确认只读、读写端口共用一个 Bean，并在关闭和重建容器后读取
合成凭据、幂等删除文件及 DEK。目录与锁由测试按 Bootstrap 契约提供，该测试不
等同于完整 Bootstrap 启动、操作系统重启、新 JVM 全链路或真实 SSH 登录验证。
进程强制终止与断电恢复仍待对应交付阶段验证。

`WindowsCredentialManagerKeyStore` 通过 JNA 5.19.1 的四个原生函数绑定访问当前
Windows 用户的通用凭据条目。条目名称为 `<namespace>/dek/<uuid>`，正文固定为
32 字节 DEK，创建拒绝覆盖已有条目。使用 CRED_PERSIST_LOCAL_MACHINE 保存本机
当前用户后续会话可读取的条目。生产与测试使用不同命名空间。

Windows 专项包含真实密钥链往返、独立数组、重复及并发创建拒绝、幂等删除、
命名空间隔离和新 JVM 读取。新 JVM 只接收命名空间、UUID 和随机 DEK 的摘要，
凭据正文不经参数、环境变量或输出传递。测试结束后只删除本次随机命名空间条目。
原生函数模拟测试验证错误码、cause、参数校验和读取内存清零后 CredFree 释放。
这些测试不等同于重启操作系统、签名安装包或精简 Runtime 验证。

具体实现放置在：

```text
com.lavyoung.ai.linkssh.execution.internal
```

其他模块禁止访问 `internal` 包。

## 依赖关系

```text
linkssh-execution
├── linkssh-shared-kernel
├── linkssh-host
├── linkssh-governance
└── linkssh-local-storage（仅 Infrastructure 使用）
```

只允许访问依赖模块的公开 API。

## 安全约束

任何由 AI 模型产生的命令都必须先经过治理模块，不允许 Agent 绕过治理流程直接操作 SSH Client。

本地凭据实现还必须满足：每次加密生成新的 12 字节 GCM nonce；AAD 绑定文件格式、
凭据类型和 `CredentialReference`；更新通过同目录临时文件和原子替换完成；密钥链
或文件不可用时明确失败，禁止任何明文或弱保护降级。Java 数组和 JNA `Memory`
只能进行尽力清零，不得对 JVM、密码学实现或操作系统内部副本作绝对清零承诺。

## 验证

自动化验证使用进程内 Apache MINA SSH Server，不依赖开发者个人服务器：

```powershell
mvn -pl linkssh-execution -am test
```

验证 SSH Spring 启停与真实回环会话关闭时使用：

```powershell
mvn -pl linkssh-execution -am "-Dtest=SshSessionConfigurationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

只验证 Credential Store 端口边界时使用：

```powershell
mvn -pl linkssh-execution -am "-Dtest=SshCredentialStorePortTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

验证正文与加密文件编解码时使用：

```powershell
mvn -pl linkssh-execution -am "-Dtest=CredentialPayloadCodecTest,CredentialFileCodecTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

这 38 个专项用例覆盖字段边界、格式拒绝、密码和私钥往返、文件截断及附加数据、
密文与标签篡改、UUID 替换、错误 DEK 和重复加密的 nonce 差异。测试使用合成材料，
凭据文件编解码测试通过真实 JCE 实现执行加解密。

验证真实文件操作、脱敏日志与异常链时使用：

```powershell
mvn -pl linkssh-execution -am "-Dtest=AesGcmCredentialFileStoreTest,CredentialStoreUnavailableExceptionTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

以下 Windows 专项会创建并清理独立命名空间的合成测试 DEK，平台不可用时明确失败，
非 Windows 主机按平台条件跳过：

```powershell
mvn -pl linkssh-execution -am "-Dtest=WindowsCredentialManagerKeyStoreTest,WindowsCredentialManagerKeyStoreIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

验证真实 Windows 凭据 Spring 装配与容器重建后读取时使用：

```powershell
mvn -pl linkssh-execution -am "-Dtest=WindowsCredentialConfigurationIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

如需使用受控真实服务器做可选验证，必须先阅读
[真实 SSH 服务器冒烟测试指南](../docs/development/ssh-real-server-smoke-test.md)。
不得为完成冒烟测试而关闭主机密钥校验，也不得把服务器地址、账号、密码或
私钥提交到仓库。
