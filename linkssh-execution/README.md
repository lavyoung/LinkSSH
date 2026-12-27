# LinkSSH Execution

`linkssh-execution` 是 SSH 执行上下文，已提供会话生命周期、服务器公钥探测与确认、密码凭据管理和 Shell/PTY
后端能力。命令执行、文件传输和执行事件属于本上下文的规划职责，不能据此认为其完整业务链路已实现。范围与进度见[项目规划](../PROJECT_PLAN.md)。

## 公开 API

公开契约位于 `com.lavyoung.ai.linkssh.execution`，使用项目自有命令、结果和值类型，不泄漏 MINA、JNA 或 Spring 类型。

| 门面                      | 已提供的能力                                   |
|---------------------------|------------------------------------------------|
| `SshSessionManagement`    | 按可信调用者连接、查询和断开 SSH 会话          |
| `SshHostKeyManagement`    | 观察服务器公钥，签发并消费限时确认记录         |
| `SshCredentialManagement` | 保存密码、编排主机关联及受控凭据删除           |
| `SshTerminalManagement`   | 打开终端、写入、按位置读取、调整字符尺寸和关闭 |

`SshSessionId` 与 `SshTerminalId` 分别标识父连接和 Shell；`SshTerminalSize` 表示字符列/行，不是像素。`SshTerminalData`
是需要关闭并清零的短生命周期数据副本，单块上限 16 KiB。读取副本的关闭不代表确认消费。

## 目录与依赖

```text
execution
├── 公开门面、命令、结果和值类型
└── internal
    ├── application/                    # 用例、归属与终端登记
    │   └── port/outbound/              # 会话、终端、探测及凭据端口
    ├── validation/                     # 模块内部时长校验
    └── infrastructure
        ├── ssh/                        # MINA 传输、通道、有界 I/O 与生命周期
        └── credential/                 # AES-GCM 文件及原生 DEK Adapter
```

依赖 Shared Kernel、Host、Governance 的公开 API；Local Storage 仅供 Infrastructure 使用。当前没有独立 `domain`
目录，领域规则需要时再按职责进入该层且保持框架无关。Application 不引用 SDK 或 Infrastructure。Controller
和其他模块不能直接访问端口、注册表或底层 SSH Client。Agent 产生的操作必须通过受治理的公开能力，不绕过授权与审批。

## 会话与首次信任

连接用例通过 `HostManagement.prepareConnection` 获取同一配置快照。缺少条件返回 `ConfigurationRequired`
，不访问网络或解析凭据；主机不存在返回空结果。数据库事务不包裹 SSH 网络等待。

可信调用者 UUID 由认证入口提供。连接前原子预留归属及容量，连接中与已连接共同计额；清理成功后才释放。重复标识或容量不足返回
`Busy`。非所属会话查询与不存在统一为空，断开为幂等无操作，不能借此探测他人资源。

显式关闭使用调用预算，失败补偿与自然断连清理使用部署预算。单连接锁等待尚不计入底层关闭预算；自然断连在查询或显式关闭时清理，尚无后台清扫。异常及
suppressed 保留，不把资源清理失败伪装成成功。

公钥探测只观察、不认证、不建立信任。确认记录有界、限时、单次消费，并绑定调用者、主机和目标快照。确认用例重新核对配置后调用 Host
公开 API 保存信任；不能由客户端任意提交指纹并直接授信。

## 终端与资源所有权

终端复用已有父连接打开 PTY，不重新登录。每个父连接最多一个终端；不同父连接可独立交互。打开中也占用额度，迟到结果不能移除新登记，网络操作不占全局注册表锁。

`SshTerminalPort.open` 返回句柄前，SSH 适配器负责候选 Shell 的清理。交付后由
`SshTerminalApplicationService` 负责最终回收，`SshTerminalRegistry` 维护真实终端的归属及额度。
公开的 `Opened` 只交付标识和尺寸。调用方可请求关闭，无法取得通道句柄或直接释放终端额度。
WebSocket 绑定、消费 ACK 和传输任务属于 [Interfaces](../linkssh-interfaces/README.md)。

输出使用固定容量环形缓冲，保留已交付但未确认的字节。`read(offset)` 确认此前已交付的字节，再读取下一块；确认后清零。缓冲满时施加背压，不静默丢弃。并发读取返回
`READ_BUSY`。正常 EOF 的尾部保留至确认，父连接终止与正常 Shell 退出分别处理。

每个 Shell 最多一个输入写入任务，忙时不排队。写入副本由任务清零；超时、故障或中断后清理本 Shell，不自动重放。写入返回不代表远程命令执行成功。resize
使用字符尺寸，提交返回不代表服务器确认。

终端句柄组合输入、输出、Shell 和父连接监听器。显式关闭保留父连接。父连接监听回调提交受跟踪的清理，
前台可以观察后台失败。已登记通道在关闭成功后才移除，失败时保留登记和额度。SDK 的同步关闭可能超过等待预算。

应用停止时拒绝新预留，在注册表锁外清理并有界等待打开操作收尾。停机后才返回的候选通道由打开方负责补偿关闭。
若补偿失败，注册表保留原句柄、首次故障和额度，唤醒等待方报告失败。该通道不参与活动终端查询或读写。
同一服务实例再次执行停机清理时可重试关闭，并发调用中仅一方负责重试。成功后释放占位，不重新打开终端。
资源交接与回收要求见 [ADR-0016 第 1 至 3 节](../docs/adr/0016-terminal-stream-ownership-and-flow-control.md)。

Spring 依赖关系保证终端应用服务先于父会话适配器销毁，父会话再先于凭据解析器释放。

| 部署配置                                   | 默认值  | 含义                               |
|--------------------------------------------|---------|------------------------------------|
| `linkssh.ssh.max-sessions`                 | `32`    | 连接中与已连接会话合计额度         |
| `linkssh.ssh.timeouts.close`               | `5s`    | 父会话后台清理预算                 |
| `linkssh.ssh.terminal.max-terminals`       | `32`    | 打开中与已登记终端合计额度         |
| `linkssh.ssh.terminal.output-buffer-bytes` | `65536` | 每个终端的未确认输出缓冲           |
| `linkssh.ssh.terminal.timeouts.close`      | `5s`    | 终端补偿、父连接终止和停止清理预算 |

上述缓冲乘积只表示确认缓冲容量，不代表 SSH 子系统总内存上限。HTTP
调用等待预算另见 [Interfaces](../linkssh-interfaces/README.md)。Shell/PTY 已实现，WebSocket、原生桥接和 xterm.js
数据链路仍未接通；后续按 [ADR-0016](../docs/adr/0016-terminal-stream-ownership-and-flow-control.md)实施。

## 凭据存储与平台装配

只读 `SshCredentialResolverPort` 仅按 `CredentialReference` 返回可关闭的 `SshCredentialMaterial`；写入能力由
`SshCredentialStorePort` 隔离。密码/口令使用字符数组，私钥和 DEK 使用字节数组，认证结束立即清理。公开凭据管理门面不提供秘密读取接口。

`configurePassword` 编排保存与 Host 关联：已知拒绝补偿本次新引用，关联结果未知不自动删除或重试，补偿失败保留原原因。Host 与
SQLite 只保存引用，不保存凭据正文、密文、文件路径或格式版本。

`AesGcmCredentialFileStore` 组合通用加密文件与内部 `CredentialEncryptionKeyStore`。每个凭据独立生成 32 字节 DEK，仅 DEK
进入系统密钥链。正文文件使用 AES-256-GCM、每次随机 12 字节 nonce，AAD 绑定格式、版本、类型及凭据
UUID。更新使用同目录临时文件和原子替换，同引用操作通过分段锁串行化。

文件编码包含 `LSHC` 标识、版本、类型、nonce 长度、nonce、密文及 16 字节 GCM 标签；密码和口令上限 16,384 个 char，私钥上限 1
MiB。完整格式、安全边界及恢复约束见 [ADR-0006](../docs/adr/0006-platform-native-credential-storage.md)
。密钥链或文件不可用时明确失败，禁止明文或弱保护回退。

确认凭据不存在返回空结果；存储失败通过 `CredentialStoreUnavailableException` 和 `CredentialStoreFailure` 分类，保留
cause/suppressed。存储操作日志使用脱敏诊断，不直接输出原异常消息或秘密正文。Java 数组与 JNA Memory 为尽力清零，不保证
JVM、密码学实现或系统内部副本绝对清除。

本地桌面统一使用 `desktop-local`。`LocalCredentialConfiguration` 组合文件存储与应用服务，`PlatformCredentialConfiguration`
集中选择原生 DEK Adapter。Windows 通过 JNA 调用 Credential Manager，条目名为 `<namespace>/dek/<uuid>`，只保存固定 32 字节
DEK；macOS Keychain、Linux Secret Service 和远程 Vault 尚未实现，未支持平台明确失败。平台选择不进入通用用例，目录由 Bootstrap
注入，详见 [ADR-0014](../docs/adr/0014-desktop-local-and-platform-assembly.md)。

SSH 传输统一由 `SshIoTransport` 为每个客户端/测试服务器创建官方 MINA 工厂，不按操作系统分叉。Windows NIO2
关闭竞争的定位与选择依据见[诊断记录](../docs/development/mina-nio2-shutdown-diagnosis.md)
和 [ADR-0013](../docs/adr/0013-cross-platform-ssh-io-transport.md)；macOS 实机与制品仍须单独验收。

## 验证

在仓库根目录执行：

```powershell
mvn -pl linkssh-execution -am test
```

测试覆盖用例编排、容量/归属、并发关闭、消费确认、真实回环 SSH、Spring 生命周期、凭据编码、文件故障恢复及脱敏。凭据编解码测试使用合成材料与真实
JCE；文件测试使用临时目录，不访问个人数据。

Windows 原生专项会创建并清理独立随机命名空间中的合成测试 DEK，非 Windows 按平台条件跳过：

```powershell
mvn -pl linkssh-execution -am "-Dtest=WindowsCredentialManagerKeyStoreTest,WindowsCredentialManagerKeyStoreIntegrationTest,WindowsCredentialConfigurationIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

跨 JVM
往返不等同于操作系统重启、断电恢复或签名安装包验收。可选真实服务器验证按[冒烟指南](../docs/development/ssh-real-server-smoke-test.md)
执行，不关闭主机密钥校验，不提交地址、账号或秘密。功能验收证据见 [SSH 连接验收](../docs/development/ssh-connection-acceptance.md)。
