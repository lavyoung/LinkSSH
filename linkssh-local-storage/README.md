# LinkSSH Local Storage

`linkssh-local-storage` 按 [ADR-0008](../docs/adr/0008-reusable-local-storage-support.md)
提供本地文件权限与目录独占锁技术支持，不承载凭据加密、系统密钥链、SQLite、日志或业务错误映射。

## 公开 API 与目录

公开类型直接位于 `com.lavyoung.ai.linkssh.localstorage`，模块元数据声明独立的 `localstorage` 模块：

- `OwnerOnlyFileAccess`：POSIX/ACL 文件属性、受限目录及临时文件创建、已有目录校验。
- `ExclusiveDirectoryLock`：固定锁文件的独占锁、所有权与关闭释放。

实现使用 JDK 文件系统 API，不依赖其他 LinkSSH 模块。Bootstrap 和 Execution Infrastructure 消费公开类型；Domain、Application
和 Interfaces 不直接使用本技术模块。

## 使用约束

POSIX 目录权限为 0700、文件为 0600；Windows 使用所有者 ACL。已有目录只检查，权限不满足时失败，不擅自修复或放宽。调用者提供可信目录并负责资源生命周期；文件锁要求所有写入者遵守同一协议。

关闭锁对象释放文件锁，保留目录及固定锁文件，不删除数据库或凭据。目录锁不自动扩展为其他路径或整个应用的单进程保证。Windows
路径已有真实文件与跨进程测试；POSIX 分支及 macOS 实机须在对应平台验收。

## 验证

在仓库根目录执行：

```powershell
mvn -pl linkssh-local-storage -am test
```

覆盖受限创建、已有宽权限目录拒绝、跨进程竞争、关闭与重新取锁。Bootstrap 和 Execution
各自验证实际装配与权限变化后的拒绝，不以工具测试替代调用链验证。进度与证据统一见[项目规划](../PROJECT_PLAN.md)。
