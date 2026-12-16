# LinkSSH Local Storage

本模块按 ADR-0008 提供本地文件安全技术支持。

## 公开类型

- `OwnerOnlyFileAccess` 统一 POSIX/ACL 文件属性、受限目录及临时文件创建与目录校验。
- `ExclusiveDirectoryLock` 管理固定锁文件的独占锁和资源释放。

包名为 `com.lavyoung.ai.linkssh.localstorage`。技术类直接放在根包，模块元数据
声明独立的 localstorage 模块。生产操作使用 JDK 文件系统 API。

## 依赖方向

Bootstrap 及 Execution Infrastructure 消费本模块公开类型。本模块不依赖其他
LinkSSH 模块，Domain、Application 和 Interfaces 不直接使用本模块。

## 范围

集中维护目录 700、文件 600 和 Windows 所有者 ACL。已有目录只检查，权限不满足
时失败。调用者负责配置可信应用目录，文件锁需要所有写入者遵守相同协议。

凭据加密、密钥链、SQLite、日志及业务失败映射属于各自上下文。

## 当前状态

已完成模块、权限与锁行为测试，并修正 Windows 新建目录默认所有者及阻塞取锁问题。
Windows 下 8 个测试中 7 个通过、1 个 POSIX 测试跳过，覆盖真实跨进程竞争、关闭后
重新取锁和已有宽权限目录拒绝。Bootstrap 已迁移并通过 Spring 生命周期与
模块边界测试；Execution 已复用目录校验与临时文件创建，通过权限变化拒绝、并发及
故障恢复回归。POSIX 分支仍需对应平台验证。

```powershell
mvn -pl linkssh-local-storage -am test
```
