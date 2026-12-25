# ADR-0014：分离本地桌面装配与平台密钥存储

- 状态：Accepted
- 日期：2026-12-14
- 决策者：LinkSSH Maintainers
- 关系：补充 ADR-0005、ADR-0006、ADR-0010 和 ADR-0013；替代其中以 local-windows 同时表示部署模式与操作系统的装配约定

## 背景

当前 local-windows Profile 同时控制本地认证、启动关闭协议、SSH 会话、终端、
HTTP 入口和 Windows Credential Manager。只有系统密钥存储依赖 Windows，
其余能力继续使用该名称会导致未来 macOS 复制配置或遗漏安全组件。

WindowsCredentialConfiguration 同时创建平台 DEK 存储、AES-GCM 文件存储和凭据
应用服务，需要将变化原因不同的装配拆开。此调整由用户明确授权，不新增模块、
依赖、远程认证或尚未完成的 macOS Adapter。

## 决策

1. 统一使用 desktop-local Profile 表示受控本地桌面后端。同步替换 Java 装配、
   YAML、日志资源、Tauri 启动参数、测试夹具及当前使用说明；不保留旧 Profile
   别名。Profile 不用于伪装或选择操作系统。
2. SSH、终端、凭据应用服务和 HTTP 适配保留一份实现。当前随 desktop-local
   装配，不机械移除安全启用条件，也不因此向默认或远程部署开放入口。
3. Execution 的 LocalCredentialConfiguration 只组合已注入的
   CredentialEncryptionKeyStore、受限目录、AES-GCM 文件存储和公开凭据用例。
   不读取平台路径，不判断操作系统，不引用具体 Windows Adapter。
4. Execution 的 PlatformCredentialConfiguration 是原生 DEK Adapter 选择入口，
   复用已有 JNA Platform 检测真实运行平台。当前只选择已实现的 Windows Adapter；
   未支持的平台抛出 OPERATION_UNSUPPORTED 分类的 CredentialStoreUnavailableException，
   使本地桌面启动失败。不提供内存、明文文件或其他弱保护回退，不将平台检测下沉
   到 Domain、Application、Controller 或文件加密实现。Windows Adapter 保留自身
   平台前置校验，防止绕过 Spring 直接使用时误加载原生库。
5. Bootstrap 继续提供路径、权限与目录锁生命周期；业务模块不计算用户数据根目录。
   桌面进程流程继续复用，仅由 cfg (windows) 保留 Windows 创建进程专属选项。
   一体包仍限定受控环回地址、随机端口和 stdin 认证；不将这些安全不变量开放为
   任意地址配置。日志仍走 stderr，stdout 专供机器协议。
6. 纯客户端继续通过编译 feature 排除 Java 后端启动链路和资源，不传入上述 Profile，
   不回退本地后端。远程认证、凭据 Vault 与平台 Keychain 后续按各自边界实现。
7. macOS 实现时只新增原生 DEK Adapter 并扩展平台装配，联合验证目录权限、页面
   Origin、签名授权、Intel/Apple Silicon Runtime 与原生库及桌面生命周期。
   本次不增加未验证的 macOS Origin，不宣称 macOS 一体包已经可用。

## 验证方式

- 真实 Spring 容器验证通用配置不依赖 Windows 类型、平台配置按真实平台选择、
  非 Windows 模拟平台明确拒绝、Profile 关闭无凭据 Bean，不加载原生库。
- Windows 真实系统密钥链与文件组合验证保存、容器重建后的读取和完整删除，使用
  随机测试命名空间及合成凭据，finally 删除本轮资源。
- 回归本地认证、白名单、Banner、stderr 日志、就绪及关闭协议，SSH 会话和终端
  生命周期；原生进程夹具验证实际参数，防止只改 Java 遗漏桌面启动入口。
- 运行受影响 Maven 模块及 clean verify，包含 ArchUnit 和 Spring Modulith。
- 执行 package:check、package:verify 及两种 Cargo feature 检查，验证交付隔离。

## 后果与备选

当前实施验证：Windows 下凭据/SSH/终端装配专项 30 项、Bootstrap/HTTP 专项
127 项通过；Execution 及依赖回归通过，全量 clean verify 共 883 项、零失败/错误、
3 项平台条件跳过，包含 ArchUnit 15 项和 Modulith 2 项。十份消费 POM 无未解析
revision；新后端 JAR 仅保留 desktop-local 的部署与日志资源。package:check、
package:verify 12 项、两种 Cargo feature 检查和真实 Java 子进程协议 20 项通过。
WindowsCredentialManagerKeyStore 无源码变更；未实现 macOS Adapter，未重建
桌面 ZIP/安装包，也不将这些结果表述为 macOS 可运行性验证。

平台 Adapter 变化不再要求复制文件存储、应用服务或 Controller。代价是替换所有
开发入口的旧 Profile，现有发布制品不会自动更新，需后续受控重新打包。

不采用 local-windows/local-macos 两套复制配置，不新增全局常量大杂烩，也不为
尚未实现的服务器装配提供空认证或占位 Vault。后续出现多个真实平台实现时，
仍在同一基础设施装配入口选择，不提前建设插件注册框架。
