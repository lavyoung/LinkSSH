# Windows MINA NIO2 后台关闭异常定位

## 结论与范围

在本项目 Java 21.0.4、Apache MINA SSHD 2.20.0、Windows 环境，已将
`IllegalStateException: Executor has been shut down` 缩减到无 SSH 客户端、
无认证、无会话和无终端业务的监听器启动/关闭程序。

本次堆栈来自内嵌测试服务器的异步 accept 取消回调，与终端输入、凭据存储、
前端或应用层会话表无关。问题位于 Windows NIO2 异步完成通知与 MINA
`NoCloseExecutor` 关闭语义的交界。最初定位阶段未修改生产关闭实现、
JDK、依赖、I/O Provider 或测试服务器生命周期；后续传输切换进度见下文。

## 复现实验

[独立 JVM 诊断程序](reproducers/Nio2ShutdownDiagnostic.java) 不由 Surefire 自动执行。
仅监听环回随机端口，没有外部连接和 SSH 握手；完整原始异常仍打印到 stderr。
默认未捕获异常处理器仅用于独立诊断进程的计数，结束后恢复，不能放进应用或
JUnit 进程作为异常屏蔽方案。

同一份程序、同一 JDK 和相同 NIO2 关闭顺序的实际记录如下：

| 模式                                                | 轮数 | 后台未捕获异常 | 包装已关闭且底层池仍运行时的迟到提交 |
|-----------------------------------------------------|-----:|---------------:|-------------------------------------:|
| `server`：默认 MINA SshServer 启动后 stop(false)    |  100 |             10 |          未在默认 SDK 包装上安装探针 |
| `wrapped`：直接 JDK NIO2，外包 MINA NoCloseExecutor |  500 |            150 |                                   24 |
| `raw`：同样 NIO2，直接使用同类底层池                |  500 |              0 |                                    0 |

最初另一次 server 实验为 100 轮出现 11 次，说明次数受竞争时序影响。
wrapped 最终记录还包括 146 次提交前状态探测；与 150 次异常不必相同，
因为状态探测和 SDK 真正执行之间也可以发生关闭。raw 对照零次不是跨平台、
所有负载下绝不发生类似问题的证明，也不是替换生产线程池的修复授权。

程序结束前有界检查诊断 JVM 的 IOCP 工作线程退出，没有通过固定延时消除
竞争；未让已经关闭的执行器继续接收任务，也未吞掉异常。

## 触发链路

```text
MINA 解绑并关闭监听 socket
  → Windows 取消尚未完成的 accept
  → NIO2 工厂关闭 AsynchronousChannelGroup
  → JDK shutdownExecutors 调用 NoCloseExecutor.shutdown
  → 包装的 closeFuture 被置为完成，isShutdown/isTerminated 立即为 true
  → 迟到的 IOCP AcceptTask.failed 尝试间接派发完成回调
  → NoCloseExecutor.execute 检查失败并抛 IllegalStateException
  → IOCP 后台线程未捕获异常，JUnit 测试线程没有因此失败
```

部分记录中 NoCloseExecutor 已关闭而真实底层池的 isShutdown 仍为 false，
因此不能简单归因为用户过早 shutdown 了真实线程池。

## 直接源码证据

以下路径均核对了实际使用版本的本地 sources.jar / JDK src.zip：

- MINA `Nio2ServiceFactory`：用 `ThreadUtils.noClose(getExecutorService())`
  建立 AsynchronousChannelGroup；关闭时 shutdownNow、awaitTermination，再关闭
  底层服务工厂。
- MINA `Nio2Acceptor.unbind`：移除监听地址后关闭异步监听 socket。
- MINA `NoCloseExecutor.shutdown` / `shutdownNow`：关闭包装的 closeFuture，
  不关闭底层执行器；isShutdown 和 isTerminated 读取包装状态。execute 在包装
  已关闭时通过 ValidateUtils 抛 IllegalStateException。
- JDK `AsynchronousChannelGroupImpl.shutdownNow`：关闭通道和 handler 后执行
  shutdownExecutors，调用传入执行器的 shutdown。
- JDK `WindowsAsynchronousServerSocketChannelImpl.AcceptTask.failed`：设置失败
  结果后仍通过 Invoker.invokeIndirectly 派发 CompletionHandler。
- JDK `Invoker.invokeIndirectly`：派发到 group 的执行器，此处的包装状态检查
  产生异常；其拒绝捕获分支只处理 RejectedExecutionException。

其中，包装的终止状态并不代表底层执行器或所有 IOCP 完成通知已排空，不能仅凭
group.awaitTermination 返回，就证明迟到回调不可能再派发。

## 原有测试为什么仍然成功

原报告中的栈被 Surefire 捕获到
`ApacheMinaSshSessionAdapterIntegrationTest.shouldReleasePreviousConnectionWhenReconnectingSameSessionId`
的 stderr；更早运行还落在其他 testcase 下。后台回调可跨越上一用例结束与
下一用例开始，XML 的归属不是它由该业务方法触发的充分证据。

测试每次启动/关闭一个 SshServer 放大了触发机会，但不是复现的必要业务条件。
server 最小程序没有项目客户端、共享 serverExecutor 或重连操作，仍可触发同栈。
故障发生在独立 IOCP 线程，不自动转成 JUnit 断言失败，构建绿色不能代表后台
完全无故障。

## 上游记录与影响边界

Apache 的 [SSHD-1065](https://issues.apache.org/jira/browse/SSHD-1065) 记录了相同
NoCloseExecutor → AsynchronousChannelGroupImpl → Windows IOCP 链路；该报告的
具体回调是客户端 ReadTask，所列影响版本为 2.5.1，页面状态为 Open / Unresolved，
没有列出修复版本。它支持这是已有同类 SDK 交互问题，但不能单独证明当前
2.20.0 的全部触发条件，也不能作为升级某版本即可解决的证据。

本次实际栈属于服务端 AcceptTask。LinkSSH 的生产 SSH 连接作为客户端，不会
运行这个监听 accept 分支；但上述 ReadTask 上游记录意味着不能据此断言生产
客户端完全不受同类关闭竞争影响。

后续修复需要围绕 SDK/NIO2 的回调排空与执行器生命周期评估。复用测试服务器
只能减少关闭次数，固定 sleep、屏蔽未捕获异常、删除负向测试或绕过主机密钥
校验都不能作为根因修复。

后续已按用户修复及 macOS 兼容要求选择
[ADR-0013 的统一 MINA 传输方案](../adr/0013-cross-platform-ssh-io-transport.md)。
Windows 参考 MINA 启停五百轮、十二项回环及精简 Runtime 检查通过；生产依赖、
统一工厂及客户端入口已切换，六处测试服务器也显式选择 MINA。三十一项专项和
全量 Maven 共 779 项通过，零失败/错误、三项平台条件跳过；本轮报告未检出既有
后台关闭异常栈。macOS 实机待验收。该方案绕开已复现的 NIO2 实现，不等同于
修复上游 NIO2 工厂本身。

## 本地执行

在仓库根目录运行。现有 Surefire 报告提供本项目实际依赖的 classpath；报告
不存在时，先执行原会话集成测试生成报告：

```powershell
mvn -pl linkssh-execution -am "-Dtest=ApacheMinaSshSessionAdapterIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test

$diagnosticReport = [xml](Get-Content -Raw 'linkssh-execution/target/surefire-reports/TEST-com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh.ApacheMinaSshSessionAdapterIntegrationTest.xml')
$diagnosticClasspath = ($diagnosticReport.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
$diagnosticJava = 'D:\GLOBAL_ENV\jvms\store\jdk-21.0.4\bin\java.exe'

& $diagnosticJava --class-path $diagnosticClasspath --source 21 docs/development/reproducers/Nio2ShutdownDiagnostic.java server 100
& $diagnosticJava --class-path $diagnosticClasspath --source 21 docs/development/reproducers/Nio2ShutdownDiagnostic.java wrapped 500
& $diagnosticJava --class-path $diagnosticClasspath --source 21 docs/development/reproducers/Nio2ShutdownDiagnostic.java raw 500
```

`BACKGROUND_FAILURES` 才是本次观察到的异常计数。诊断程序退出码为零仅表示
实验完成，不表示已经修复；异常次数随调度变化。全部临时输出直接返回控制台，
不生成仓库根目录日志，也不改变全局 Java/Maven 配置。

诊断程序的 server 模式显式设置 NIO2 提供者，避免新增 sshd-mina 依赖后自动
发现 MINA 而改变历史复现条件。该设置仅用于独立诊断程序，不进入生产或回环测试。
