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

如需使用受控真实服务器做可选验证，必须先阅读
[真实 SSH 服务器冒烟测试指南](../docs/development/ssh-real-server-smoke-test.md)。
不得为完成冒烟测试而关闭主机密钥校验，也不得把服务器地址、账号、密码或
私钥提交到仓库。
