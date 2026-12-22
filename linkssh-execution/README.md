# LinkSSH Execution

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

当前教程进入第 1-7 节，`SshTerminalId` 和 `SshTerminalSize` 已由用户写入，
Execution 及其依赖模块编译通过。前者独立标识终端生命周期，后者以字符列/行表达打开和
resize 共用的尺寸，范围 1..1000 属于产品输入约束。标识不作为授权证明，
不暴露 MINA 类型。Shell/PTY、有界输入输出和入站传输仍待后续实现。

`SshTerminalManagement` 生命周期门面已由用户写入并通过模块编译，收拢打开、调整尺寸及关闭，
以嵌套命令/结果表达公开契约，不增加 CRUD 接口。打开须先验证已认证父连接的
调用者归属，再注册终端；旧连接注册表的可信身份绑定是后续实现前置条件，
不能仅凭已连接状态或 UUID 开通终端，不表示已实现 Shell/PTY 或公开终端路由。
当前手写块为 `SshTerminalData`：输入输出共用的原始字节载体，单块 1..16 KiB，
复制有效区间，关闭清零且普通文本表示脱敏。源和复制出的目标由调用方清理。
字节载体已由用户写入，四项所有权/边界/清理 JUnit 专项通过。下一手写块在现有
门面增加 write 和嵌套 WriteResult，整块交给底层才返回 WRITTEN，未写入时才可
返回不可访问或 INPUT_BUSY。部分提交结果不确定时关闭该终端且不自动重放；
父 SSH 连接可以保留。write 契约已由用户写入并通过模块编译。
当前手写块为 read、ReadResult、Output 和 ReadState。输出按字节位置顺序读取，
消费完成后推进位置作为确认，尚未确认的输出不能返回即删除；缓存仍须有界。
空闲、正常结束、不可访问、位置不可用和并发读取分别表达。返回块由调用方关闭，
清理副本不等于确认消费。read 契约已写入并通过模块编译。
当前手写内部 `SshTerminalPort`，open 返回受管理的 Channel 句柄，内部读写/
resize/close 复用公开契约。应用层管理调用者、终端 ID 与句柄的关联，注册失败
须关闭句柄；适配器负责打开失败回收及父连接关闭/替换协调。端口已由用户写入
并通过模块编译。当前手写包内 `SshTerminalRegistry`，管理原子打开占位和活动
句柄，容量包含打开中资源，以原对象身份防止迟到结果移除新资源。网络和通道
关闭在注册表锁外执行，清理完成后才释放登记。注册表已写入，六项实际回归与
数据块四项回归合计十项通过。当前手写包内 `SshSessionOwnership`，记录 SSH
连接的可信调用者归属；连接中和已连接共同计额，资源回收后释放。该组件不
代表连接存活，也尚未接入原连接门面/Controller。后续改齐身份传入和生命周期
后才开放终端入口；应用编排、缓存、背压及真实通道尚未实现。
归属组件已写入，六项实际回归与注册表/数据块合计十六项通过。下一块同步迁移
公开连接命令、状态查询、断开、应用服务、Controller 和装配。身份由可信入口
提供，不保留无身份旧签名；组件当前尚未接入旧连接链路。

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
- `SshConnectionResult`：互斥表达连接成功、失败或仍需配置的密封结果
- `SshConnectionFailure`：隔离底层客户端异常的稳定失败分类
- `SshSessionManagement`：连接、断开与状态查询公开应用门面，ConnectCommand 仅包含
  主机及会话标识和正数超时，主机不存在返回空结果，不发起网络连接

`SshSessionApplicationService` 调用 HostManagement.prepareConnection；Ready 才委托
内部 SshSessionPort，Pending 返回 ConfigurationRequired 及缺失条件，不发起网络
连接、不解析凭据、不注册会话。主机不存在仍返回空结果。服务不访问 Host internal，
不从列表/详情 DTO 拼装连接目标，不以数据库事务包裹网络等待。
服务的纯依赖构造器由 Lombok 生成，NonNull 保留必需依赖校验。30 个命令、应用及
装配专项测试通过；公开门面已在真实回环 SSH 测试中完成认证，测试的 Host 查询与
凭据解析器为替身，不代表持久化和平台密钥链到 SSH 的全链路已经验收。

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
`local-windows` Profile 下单例装配探测端口与信任门面。五个专项测试通过，验证
无需凭据解析器、Profile/依赖/单例、回环探测不认证和确认状态的容器生命周期。
Host 使用公开门面替身；受保护 HTTP 和前端尚未接入。受影响 Reactor 测试通过，
Execution 当前 240 项、两项条件跳过，Bootstrap 96 项通过。

`SshSessionConfiguration` 在 `local-windows` Profile 下创建现有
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
