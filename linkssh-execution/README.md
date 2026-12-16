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

- 不负责保存主机和凭据，通过 `linkssh-host` 的公开 API 获取主机连接信息
- 不自行决定命令风险，通过 `linkssh-governance` 的公开 API 请求风险判断和授权
- 不包含 AI 模型调用或提示词处理
- 不向 Agent 暴露底层 SSH Client
- 不在领域层依赖 Apache MINA SSHD、Spring 或数据库框架

## 公开 API

当前公开契约放置在：

```text
com.lavyoung.ai.linkssh.execution
```

已定义：

- `SshSessionId`：一次独立 SSH 会话的稳定标识
- `SshSessionStatus`：连接、断开和失败等会话生命周期状态
- `SshConnectionResult`：互斥表达连接成功或失败的密封结果
- `SshConnectionFailure`：隔离底层客户端异常的稳定失败分类

SSH 客户端出站端口 `SshSessionPort` 位于内部应用层，只负责连接、断开和
状态查询，不属于其他模块可以直接调用的公开 API。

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
文件存储专项测试已扩展到 23 个用例。通过门闩控制重叠执行，并检查竞争线程确实
阻塞于持锁线程，验证同引用保存/解析/删除的串行化及不同锁分段的独立推进。
在真实临时目录上注入临时文件创建、部分写入、刷盘和原子移动失败，验证旧文件和
DEK 保持不变、临时文件清理及后续恢复。测试还覆盖密钥创建前后报错、已有密文缺失
DEK 时拒绝覆盖，以及文件删除失败时保留 DEK 并允许重试。

Windows 上该专项 21 个通过，2 个 POSIX 权限用例按平台条件跳过。同目录单后端
进程约束及进程强制终止/断电恢复仍待对应交付阶段验证。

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
└── linkssh-governance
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

如需使用受控真实服务器做可选验证，必须先阅读
[真实 SSH 服务器冒烟测试指南](../docs/development/ssh-real-server-smoke-test.md)。
不得为完成冒烟测试而关闭主机密钥校验，也不得把服务器地址、账号、密码或
私钥提交到仓库。
