# 桌面交付与打包

交付类型在构建时确定，遵守 [ADR-0010](../../docs/adr/0010-build-time-desktop-distributions.md)。
没有页面模式切换。一体包只连接内置本地后端，纯客户端包中没有后端。

## 构建入口

在 linkssh-desktop 目录执行：

```powershell
npm run package:check
npm run package:verify

# 只包含 React/Tauri 的纯客户端安装包
npm run package:client

# 包含 Java 后端及 Java 21 Runtime 的一体安装包
npm run package:bundled
```

开发二进制验证可以使用 `npm run package:client -- --debug --no-bundle`，不生成安装器。
受控入口仅允许附加 --debug、--no-bundle 和 --ci；不能追加另一份配置或 feature。
直接裸发布构建会被 build.rs 拒绝，必须通过上述入口选择交付类型。

| 类型 | Cargo feature | Tauri 覆盖配置 | 输出目录 |
|---|---|---|---|
| client | 无本地后端 feature | tauri.client.conf.json | src-tauri/target/client |
| bundled | bundled-backend | tauri.bundled.conf.json | src-tauri/target/bundled |

两个制品使用不同安装标识，避免相互覆盖。共享 Tauri 配置不含后端资源；本地
进程、令牌、就绪读取模块和专用直接依赖仅由 bundled-backend 启用。

## 一体包输入资源

打包入口读取以下专用目录，整个目录已被 Git 忽略：

```text
src-tauri/bundle-input/
├── backend/
│   └── linkssh-backend.jar
└── runtime/
    ├── bin/java.exe       # Windows；其他平台为 bin/java
    ├── lib/modules
    ├── release            # JAVA_VERSION 必须为 21
    └── ...                # 完整 Java 21 Runtime 的其他必需文件
```

JAR 必须来自当前 Maven 后端构建，Runtime 应由 Java 21 的 jlink 流程准备为完整
运行镜像。不能用零散文件或假占位代替 Runtime。当前预检检查必需文件非空、Java
版本和 JAR 文件头；运行镜像完整性、JNA 加载与无 JDK 安装启动仍须后续真实验收。
缺少资源会在调用 Tauri 前失败，不会生成空壳一体包；不会自动复制已有旧 JAR。

映射后的安装资源为 backend/linkssh-backend.jar 与 runtime/。纯客户端资源清单
为空，即便工作区已经准备上述输入资源，也不会包含它们。纯客户端不包含 SQLite
JDBC，因为 Java 后端制品完全不在其资源清单内。

## 当前实现边界

本次实现构建选择、资源清单、条件编译、构建守卫和预检。现有进程对象尚未接入
Tauri 启动，就绪读取器也未完成验收，不能把打包成功视为完整一体应用已可用。
纯客户端后续从外部部署配置读取服务 URL，无需新增设置页；该读取及统一请求层
装配、远程身份认证尚待教程接入。现有 VITE_API_BASE_URL 仍是开发构建配置。

本机已验证 Windows 纯客户端开发二进制构建；完整安装器、其他平台和无 JDK
环境按各自发布验收执行。

## 检查

- npm test：前端现有测试及制品配置、资源混入、非法参数、资源预检回归。
- npm run package:verify：另运行实际 Cargo 构建守卫的拒绝测试，需要 Rust 工具链。
- cargo check --manifest-path src-tauri/Cargo.toml --locked：纯客户端编译。
- cargo check --manifest-path src-tauri/Cargo.toml --locked --features bundled-backend：一体包模块编译。
- 本地协议测试使用 --features bundled-backend；进程 fixture 需要项目指定的 JDK 21。

Tauri 使用官方的 [配置合并](https://v2.tauri.app/reference/cli/) 和
[资源映射](https://v2.tauri.app/develop/resources/) 实现两份构建覆盖配置。
