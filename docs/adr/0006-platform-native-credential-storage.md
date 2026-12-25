# ADR-0006：本地凭据采用系统密钥链 DEK 与 AES-GCM 文件混合存储

> 后续装配约定见 ADR-0014：`desktop-local` 启用通用本地桌面链路，原生 DEK
> Adapter 在基础设施配置集中选择。下文 `local-windows` 的命名与组合装配约定
> 由该决策替代，凭据存储、安全和模块封装规则继续有效。

> 后续补充：ADR-0009 明确受控凭据录入时的短期秘密载体、前端暴露边界和入口保护。
> 本文关于 React/Tauri 不接触秘密、禁止字符串及 IPC 的绝对表述在该录入边界内
> 由 ADR-0009 限定；存储架构、内部数组清理及禁止日志/持久化泄露的要求继续有效。

- 状态：Accepted
- 日期：2026-12-15
- 决策者：LinkSSH Maintainers

## 背景

LinkSSH 的 Host 聚合和 SQLite 只保存 `CredentialReference`，Execution 已通过
`SshCredentialResolverPort` 和 `SshCredentialStorePort` 隔离凭据解析与管理。
自包含桌面模式仍需要保存密码、私钥和可选私钥口令，同时不得把凭据正文写入
SQLite、日志、Prompt、审计正文或不可清除的 Java `String`。

直接把完整凭据写入系统密钥链不能形成可靠的跨平台语义。Windows Credential
Manager 的通用凭据正文存在 2560 字节上限，较大的 SSH 私钥可能无法保存；不同
平台的容量、访问控制和可用条件也不同。纯文件加密若同时把解密密钥保存在磁盘，
则不能抵御离线磁盘读取。

本地方案必须同时满足：

- 密码、私钥和可选口令使用同一种持久化语义。
- Java 后端通过应用端口访问凭据，React 和 Tauri 不直接接触秘密。
- 不依赖 Java 21 预览 API，不通过外部命令或进程间 IPC 传递凭据正文。
- 系统安全存储不可用时明确失败，不进行弱保护降级。
- 本地凭据归属于当前操作系统用户和设备，不与远程服务自动同步。

## 决策

### 1. 每个凭据使用独立 DEK

桌面本地模式采用以下混合架构：

```text
CredentialReference(UUID)
├─ 操作系统密钥链：保存该 UUID 对应的独立 32 字节 DEK
└─ 应用凭据目录：保存由该 DEK 加密的版本化凭据文件
```

每个 `CredentialReference` 必须使用独立、随机生成的 256 位数据加密密钥
（Data Encryption Key，DEK），不得让全部凭据共享一个全局 DEK。密钥链条目的
应用命名空间和凭据 UUID 必须能够唯一定位该 DEK，但不得包含凭据正文。

密码、私钥正文和可选口令统一封装后写入 AES-256-GCM 凭据文件。SQLite 只保留
业务记录中的 `CredentialReference`，不保存凭据正文、密文、DEK、文件路径或文件
格式版本。

### 2. 保持一个应用端口，内部组合两类适配职责

`SshCredentialStorePort` 是应用层唯一的本地凭据存储边界。本地实现按以下结构
组合，不新增机械式应用端口：

```text
SshCredentialStorePort
└─ AesGcmCredentialFileStore
   ├─ CredentialFileCodec
   └─ CredentialEncryptionKeyStore
      ├─ WindowsCredentialManagerKeyStore
      ├─ MacosKeychainKeyStore
      └─ LinuxSecretServiceKeyStore
```

`CredentialFileCodec` 和 `CredentialEncryptionKeyStore` 都是 Infrastructure 内部
协作者，不属于模块公共 API。Bootstrap 根据明确的平台与运行模式装配实现，并向
凭据文件 Adapter 注入应用数据目录；Execution 不读取平台路径，也不判断本地或
远程部署模式。

Spring 装配保留模块封装。Bootstrap 通过显式 `local-windows` Profile 选择本地
Windows 凭据配置，并提供名为 `linkSshCredentialDirectory` 的 `Path` Bean 和
`linkssh.credentials.namespace` 非敏感属性。目录准备、权限与单写入者生命周期
由 Bootstrap 负责，Execution 内部配置消费这些输入并创建本模块内部 Adapter。
Bootstrap 不 import Execution 的 internal 类型，其他模块继续只消费公开用例。
远程 Vault 配置使用独立装配，不能同时启用本地 Windows 凭据 Profile。

文件权限及独占锁的复用按后续 ADR-0008 实施。Bootstrap 管理资源生命周期，
Execution 在文件操作前校验权限，两者复用 local-storage 的同一技术实现。

远程模式使用独立的受控 Vault Adapter 实现 `SshCredentialStorePort`，不复用本地
密钥链或本地凭据文件。

### 3. 使用版本化且完整认证的二进制格式

本地凭据文件使用项目自有的最小二进制格式：

```text
[magic][formatVersion][credentialType][nonceLength][12B nonce][ciphertext + 16B tag]
```

- `magic` 用于拒绝错误文件类型。
- `formatVersion` 用于后续兼容迁移。
- `credentialType` 区分密码凭据与私钥凭据。
- nonce 每次加密都由安全随机数重新生成，长度固定为 12 字节，严禁在同一 DEK 下
  复用。
- GCM Authentication Tag 使用 128 位，由 JCE 与密文一并输出和验证。
- AAD 使用无歧义的二进制编码，绑定 `magic`、格式版本、凭据类型和 UUID 的固定
  16 字节表示。

解密时必须校验 magic、支持的版本、凭据类型、nonce 长度、密文最小长度、明文
字段长度上限和文件结尾，拒绝截断、超长、未知类型、附加数据、认证失败以及把
其他 UUID 的凭据文件替换到当前路径的行为。不得使用 Java 原生序列化、JSON
字符串或 Base64 字符串保存秘密。

### 4. 文件路径与故障一致性

凭据文件路径由注入的凭据目录和 UUID 确定，例如：

```text
<credential-directory>/<uuid>.cred
```

路径不是业务元数据，不进入 SQLite。实现必须防止路径穿越，并确认最终目标始终
位于注入的凭据目录内。

系统密钥链和文件系统之间不存在原子事务，必须使用以下顺序降低崩溃影响：

- 首次保存：生成 DEK 并写入密钥链，再加密到同目录临时文件，最后原子移动到目标
  文件。失败时最多留下不含凭据正文的孤立 DEK，后续可以安全清理。
- 替换凭据：读取现有 DEK，使用新 nonce 加密到同目录临时文件，再原子替换目标
  文件；普通替换不得同时轮换 DEK。
- 删除凭据：先删除密文文件，再删除密钥链中的 DEK。删除操作必须幂等，失败时
  不得谎报完整成功。

临时文件必须使用受限权限，不得写入其他目录。平台和文件系统不支持原子移动时
必须明确失败，不能退化为可能暴露半写文件的覆盖写入。未来如需轮换 DEK，必须
另行设计版本化密钥标识和两阶段迁移，不能先覆盖旧 DEK。

同一 `CredentialReference` 的保存、解析和删除必须在 Adapter 内串行化，避免两个
首次保存并发生成不同 DEK，或删除与解析交错产生不一致；不同凭据可以并行处理。
自包含桌面拓扑还必须保证同一数据目录只有一个 Java 后端实例作为写入者，不能把
单进程锁误认为跨进程一致性机制。

### 5. 平台实现

| 平台 | DEK 存储 | 凭据文件目录 | 约束 |
|---|---|---|---|
| Windows | Credential Manager，通过 JNA 调用 `CredWrite`、`CredRead` 和 `CredDelete` | `%LOCALAPPDATA%` 下由 Bootstrap 确定的 LinkSSH 凭据目录 | 保存当前用户的 32 字节 DEK，不保存完整 SSH 凭据 |
| macOS | Keychain Services，通过 JNA 调用 `SecItemAdd`、`SecItemCopyMatching`、`SecItemUpdate` 和 `SecItemDelete` | `~/Library/Application Support` 下由 Bootstrap 确定的 LinkSSH 凭据目录 | 必须验证签名应用包的访问控制和授权行为 |
| Linux | Freedesktop Secret Service，通过 D-Bus Adapter 访问 | `~/.local/share` 下由 Bootstrap 确定的 LinkSSH 凭据目录 | 首期只支持具有可用会话 D-Bus 和已解锁密钥环的图形会话 |

平台 Adapter 不可用、集合锁定、D-Bus 不可达或密钥条目丢失时，统一抛出明确的
`CredentialStoreUnavailableException` 或等价稳定失败，禁止回退到明文文件、
文件权限保护、环境变量、命令行参数、数据库密文字段或进程内临时存储。

Windows 的 DPAPI 保护 DEK 文件可以作为未来显式选择的另一种
`CredentialEncryptionKeyStore`，但不是 Credential Manager 失败后的自动降级路径。

### 6. 依赖与运行时边界

- AES-256-GCM 使用 JDK 21 自带的 `javax.crypto`，不引入 Bouncy Castle。
- Windows 和 macOS 原生调用使用 JNA 与 JNA Platform 5.19.1；版本统一由根 POM
  管理，在开始实现对应 Adapter 时再加入实际使用模块。
- Linux 实现时评估当前维护版本的 `dbus-java-core` 和所需 transport，不采用已过时
  的单体 `dbus-java:4.3.1`，也不因规划提前引入 Linux 依赖。
- Java 21 不使用 Foreign Function & Memory 预览 API，也不需要 `--enable-preview`。
- 将来升级 JDK 24 或更高版本时，classpath 部署使用
  `--enable-native-access=ALL-UNNAMED`；module path 部署必须使用实际 JNA 模块名而
  不是 Maven Group ID，并通过 `jnativescan` 和打包后的运行时验证。
- 自包含运行时必须验证 `jnidispatch` 本地库资源能够随制品加载和释放；不能只以
  Maven 测试通过代替 jlink/安装包冒烟测试。

### 7. 内存与秘密生命周期

- 密码和口令使用 `char[]`，私钥与 DEK 使用 `byte[]`。
- `SshCredentialMaterial` 保持 `AutoCloseable` 语义，认证结束后立即关闭。
- Java 临时数组在 `finally` 中使用 `Arrays.fill` 清零；项目分配的 JNA `Memory`
  在 `finally` 中调用 `clear()`。
- 禁止使用 `String`、Base64 String、环境变量、命令行参数、普通日志、异常消息、
  Trace 或审计正文传递秘密。

上述措施只能尽力缩短项目可控副本的生命周期。JCE、JNA、JVM 和操作系统可能在
内部产生不可控副本，因此不得承诺绝对清零，也不得把它描述为抵御进程内存转储。

### 8. 威胁模型和恢复边界

本方案主要防止离线磁盘读取、数据库泄露、不同系统用户读取和秘密意外进入普通
文件或日志。它不承诺抵御管理员或 root、同一用户上下文中的恶意进程、已被攻陷的
JVM/原生库以及进程内存转储。Linux Secret Service 允许同一用户会话中的进程按
其安全模型访问秘密，这属于平台边界，必须在用户文档中说明。

DEK 或密钥链条目丢失后，密文不可恢复。产品必须提供删除失效密文并重新导入凭据
的显式流程，不创建明文备份，也不静默生成新 DEK 掩盖原凭据丢失。

### 9. 失败诊断与操作日志

凭据存储失败使用稳定原因码分类，内部异常保留 cause 和 suppressed 关系，顶层消息
保持固定。原始异常链仅供内部诊断，协议适配器只返回稳定错误码与安全文案。

存储 Adapter 在操作边界统一记录 SLF4J 日志。初始化、保存、更新和删除成功使用
INFO，读取及不存在使用 DEBUG，失败使用 ERROR，记录操作阶段、凭据 UUID、原因码
和耗时。失败日志输出移除原始消息及文件名的异常栈副本，保留异常类型、代码位置、
cause 和 suppressed 关系。不得将原始 Throwable 直接交给普通日志框架。

临时文件清理失败时保留原始操作异常，并将清理异常作为 suppressed 异常关联。

## 后果

### 正面影响

- 三个平台都以“密钥链保存小型 DEK、文件保存任意合理大小密文”表达相同语义。
- Windows Credential Manager 的 2560 字节正文上限不再限制 SSH 私钥大小。
- 单个 DEK 泄露或删除只影响一个凭据，删除和未来轮换边界清晰。
- 凭据正文、密文和密钥均不进入 SQLite，也不需要转换成不可清除的 Java `String`。
- Application、SSH 会话和远程 Vault Adapter 保持与平台实现解耦。

### 代价与风险

- 密钥链与文件系统是两个资源，需要显式处理孤立 DEK、孤立密文和崩溃恢复。
- 本地凭据不能直接迁移到另一设备或另一系统用户；系统密钥链丢失时必须重新录入。
- 三个平台需要分别实现、签名、打包并通过真实系统集成测试。
- Java 和原生内存清零只能做到尽力而为，不能消除同用户恶意进程等平台风险。
- 精简 Java Runtime 与桌面安装包必须额外验证 JNA 本地资源加载。

## 备选方案

### 直接把完整凭据保存到系统密钥链

不采用。Windows Credential Manager 的通用凭据正文上限为 `5 * 512` 字节，不能
可靠容纳较大的 SSH 私钥；不同平台的容量和访问行为也会导致语义分裂。

### Windows 使用 DPAPI 直接加密完整凭据文件

不作为统一首选方案。它能安全保护 Windows 当前用户的本地文件，但无法为 macOS
和 Linux 提供同一种 DEK 管理语义。DPAPI 只保留为 Windows 显式配置的备选 DEK
后端，不允许运行时静默降级。

### 使用高层 Java keyring 库

不采用以 `String` 接收或返回秘密的高层 API。不可清除字符串会扩大秘密生命周期；
已归档或依赖陈旧原生绑定的库也不作为安全组件基线。

### 使用 Java 21 FFM API 自研绑定

不采用。FFM 在 Java 21 中仍是预览 API，不适合当前生产安全组件和 Java 21 基线。

### 使用 Rust Sidecar 或 Tauri Stronghold

一期不采用。额外进程和 IPC 会扩大凭据正文暴露面，并让 Java 后端依赖桌面进程；
Stronghold 还引入独立解锁秘密，不能直接复用操作系统登录会话，也不适合远程服务
装配。

### 纯文件加密、密钥也保存在磁盘

不采用。该方案不能抵御磁盘离线读取。系统密钥链不可用时必须失败，不能把文件
权限当作等价替代。

## 验证方式

- 单元测试覆盖二进制格式往返、所有边界长度、未知版本和类型、截断、附加数据、
  密文篡改、错误 DEK、UUID 替换以及 GCM 认证失败。
- 测试同一 DEK 下每次写入都产生不同 nonce，并验证凭据替换后仍能使用原 DEK 解析。
- 故障测试覆盖首次保存各阶段失败、临时文件清理、原子替换失败、删除部分失败和
  孤立资源恢复，不能用单个内存 Map 模拟跨资源故障。
- 平台集成测试使用真实系统密钥链验证 DEK 保存、读取、替换、幂等删除、进程重启
  后读取、锁定或不可用失败。
- 检查 SQLite、日志、异常、审计和应用配置中不出现凭据正文、密文、DEK 或文件路径。
- 验证 Java 临时数组和项目分配的 JNA `Memory` 在正常与异常路径上执行尽力清零。
- 使用打包后的精简 Java 21 Runtime 和桌面安装包验证 JNA 本地资源加载。
- Spring Modulith 和 ArchUnit 验证平台实现只存在于 Infrastructure/Bootstrap 边界。

## 参考资料

- [Microsoft CREDENTIAL 结构与正文上限](https://learn.microsoft.com/en-us/windows/win32/api/wincred/ns-wincred-credentiala)
- [Microsoft Credential Management Functions](https://learn.microsoft.com/en-us/windows/win32/secauthn/credentials-management-functions)
- [Microsoft CryptProtectData 文档](https://learn.microsoft.com/en-us/windows/desktop/api/dpapi/nf-dpapi-cryptprotectdata)
- [Apple Keychain Services](https://developer.apple.com/documentation/technotes/tn3137-on-mac-keychains)
- [JNA 5.19.1](https://github.com/java-native-access/jna)
- [JDK Restricted Methods](https://docs.oracle.com/en/java/javase/24/docs/api/java.base/java/lang/doc-files/RestrictedMethods.html)
- [JEP 472：Prepare to Restrict the Use of JNI](https://openjdk.org/jeps/472)
- [dbus-java-core](https://central.sonatype.com/artifact/com.github.hypfvieh/dbus-java-core)

## 重新评估条件

- 产品需要跨设备迁移、团队共享、集中轮换或可恢复备份本地凭据。
- 操作系统提供能够跨三平台统一满足容量、应用隔离和字节数组 API 的稳定能力。
- JNA 不再支持目标 Java 或操作系统版本，或 FFM 在项目目标 JDK 中稳定且迁移收益
  明确超过现有实现成本。
- macOS、Linux 或桌面签名/沙箱限制无法满足当前密钥链访问模型。
- 远程 Vault 的业务需求要求调整统一端口，但不得反向泄漏 Vault 类型到领域模型。
