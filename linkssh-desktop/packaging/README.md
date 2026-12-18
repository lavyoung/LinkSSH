# 桌面交付与打包

交付类型在构建时确定，遵守 [ADR-0010](../../docs/adr/0010-build-time-desktop-distributions.md)。
没有页面模式切换。一体包只连接内置本地后端，纯客户端包中没有后端。

## 构建入口

在 linkssh-desktop 目录执行：

```powershell
npm run package:check
npm run package:verify

# 一次完成后端构建、Java 21 Runtime 生成/复用与资源预检
npm run prepare:bundled -- --jdk-home D:\GLOBAL_ENV\jvms\store\jdk-21.0.4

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

## Windows 便携 ZIP

在 Windows 的 linkssh-desktop 目录执行，默认构建 Release，不生成或运行安装器：

```powershell
# 一体版先准备当前后端与运行镜像；已有输入也应在后端变更后重新准备
npm run prepare:bundled -- --jdk-home D:\GLOBAL_ENV\jvms\store\jdk-21.0.4
npm run portable:bundled

# 纯客户端无需 Java 构建资源
npm run portable:client
```

输出分别在 `src-tauri/target/bundled/portable/` 和
`src-tauri/target/client/portable/`。每次生成包含类型、版本、架构、profile 和
随机标识的 `.zip`，以及对应的 `.zip.sha256`，保留旧包，不覆盖。
如需开发调试包，使用 `npm run portable:client -- --debug` 或
`npm run portable:bundled -- --debug`，文件名及包内说明均明确标识 debug。

```text
LinkSSH/                         # 一体版 ZIP 解压后
├── linkssh-desktop.exe
├── backend/linkssh-backend.jar
├── runtime/                     # 完整 Java 21 Runtime
├── README.txt
└── portable-manifest.json        # 每个文件的相对路径、大小和 SHA-256

LinkSSH-Client/                  # 纯客户端 ZIP 解压后
├── linkssh-desktop.exe
├── connection.example.json
├── README.txt
└── portable-manifest.json
```

完整解压后运行 EXE。一体版无需用户安装 JDK 或数据库，必须保留 backend/、
runtime/ 与 EXE 的相对位置。纯客户端不含 Java 后端、Runtime 或 SQLite JDBC；
首次启动前，创建 `%APPDATA%\com.lavyoung.ai.linkssh.client\`，把示例复制为该目录
中的 `connection.json`，填写已独立部署的服务 baseUrl，修改后重启。
不要把密码或令牌放入此 URL。

便携在这里指免 LinkSSH 安装、解压运行。Windows 仍需 WebView2 Runtime，数据
和配置仍使用系统应用目录，不随 EXE 或 U 盘迁移。当前产物未签名；真实窗口及
后端认证联合验收仍遵循下文边界。

脚本复用受控 package 入口完成编译，仅按白名单整理 EXE、对应资源与说明，
不复制整个 target，不包含开发数据库、凭据、缓存或准备历史。整理过程拒绝
目录链接及明显数据库/秘密文件。PowerShell 使用标准 ZIP 路径分隔符创建压缩包，
逐项核验文件数量、路径、大小和 SHA-256；核验成功才把 `.partial` 提升为 ZIP。
中间 `.stage-*` 和失败的 `.partial` 保留用于检查，均位于被忽略的 target 中，
不自动清理其他构建产物。脚本不会启动应用窗口或业务后端。

## 一体包输入资源

使用 `npm run prepare:bundled` 统一准备，JDK 默认取当前 JAVA_HOME，也可以通过
`--jdk-home` 显式指定。只为 Maven/JDK 子进程配置 Java 21，不修改全局环境或
Maven 配置。脚本从自身位置定位仓库，读取根 POM 的 revision，执行完整的
`mvn -B -pl linkssh-bootstrap -am package`（包括测试），验证可执行 JAR 中的
启动类、就绪通知、JNA 和 SQLite JDBC，再生成 Runtime 并执行原有资源预检。

重复执行仍构建当前后端，Runtime 指纹一致时复用。prepared-inputs.json 记录
已管理资源的哈希；没有清单的已有 JAR/Runtime 或外部改动会拒绝覆盖。管理资源
替换先备份至 bundle-input/.history，文件提升失败时逆序回滚；不自动删除备份。
准备过程使用 .prepare.lock 排他锁；失败留下的临时 .prepare-* 目录保留供检查。
若进程异常结束留下锁文件，应先确认没有准备进程运行，再人工检查处理；脚本
不猜测锁是否过期。临时目录、清单和历史目录均不在安装资源映射内。

脚本只准备输入，不启动 Java 后端、桌面窗口或安装器。完成后仍通过
`npm run package:bundled` 执行单独的打包步骤。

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
缺少资源会在调用 Tauri 前失败，不会生成空壳一体包；资源准备脚本只复制本次
成功 Maven 构建后的当前版本 JAR，不从旧目录猜测制品。

映射后的安装资源为 backend/linkssh-backend.jar 与 runtime/。纯客户端资源清单
为空，即便工作区已经准备上述输入资源，也不会包含它们。纯客户端不包含 SQLite
JDBC，因为 Java 后端制品完全不在其资源清单内。

## 当前实现边界

构建选择、资源清单、条件编译、构建守卫与预检已实现。Tauri 的进程装配、就绪
读取、Endpoint 和临时认证适配已手写，分层专项通过，但未实际联合启动窗口和
真实 Java 后端，不能把编译或打包成功视为完整应用已可用。
纯客户端外部 URL 配置与统一请求层已接入；远程身份认证尚未实现，不新增模式
设置页。现有 VITE_API_BASE_URL 仅用于浏览器开发环境。

当前教程准备真实输入资源。首个 jlink 镜像使用 java.se、jdk.crypto.ec、
jdk.unsupported、jdk.charsets、jdk.zipfs，去掉调试信息、头文件与手册并压缩。
这是优先验证运行的模块基线，不是经过验证的最小模块集；Runtime 内实际
SQLite/JNA/SSH 加载及完整依赖仍需真实验收。准备时只更新清单管理的输出，不覆盖未知资源或删除数据，
不通过手动 java -jar 绕过受控启动输入。打包 Origin/CSP 与真实 HTTP 验证仍待进行。

后续已补齐 Windows 打包页面 Origin，并在 tauri.bundled.conf.json 声明一体版
CSP。受控 `npm run package:bundled -- --debug --no-bundle --ci` 构建通过，
五十四项 Node 测试、十二项打包验证及两种 feature 检查通过；尚未实测 WebView
拦截或真实 HTTP。旧 ZIP 不随源码更新，需依次运行 prepare:bundled 和
portable:bundled 才包含新的后端来源配置与前端 CSP。纯客户端 CSP 单独验收。

随后新版一体 ZIP（1c1cc0f5-2c3b-47a1-8ede-232df265f4b3）已更新并核验包内
Origin、EXE/JAR 及全部文件哈希。用户确认真实窗口和主机列表刷新可用；助手
独立启动并记录父子进程，确认 Java 只监听 127.0.0.1，正常关闭窗口后桌面、
Java 子进程和监听端口均退出。该验收未覆盖 CSP 攻击拦截或会话轮换，当前退出
回收仍由 kill/wait 兜底，不将其视为 Java 优雅关闭验收。

本机已成功构建 Windows x64 两种 Release 便携 ZIP：client 为 4 个文件、
1,908,237 字节，bundled 为 186 个文件、76,440,973 字节；逐文件与整包哈希均
通过，纯客户端无后端资源。一体版复制后的 Runtime 执行 java -version 返回
21.0.4。便携八项专项、npm test 五十四项、package:verify 十二项及两种 Cargo
feature 检查通过。未启动窗口或业务后端；完整安装器、其他平台和无 JDK 环境
按各自发布验收执行。

后续新版一体 ZIP（28059acd-db1e-417a-bd7e-c68074cb1d66）已包含受控 stdin
关闭协议，并完成真实正常关窗验收：REQUESTED、Web 服务优雅关闭日志、桌面/
Java 零退出码，无超时强杀，进程和端口清除。SQLite 文件及凭据目录锁退出后可
重新取得。数据源使用 SQLiteDataSource，不应以 Hikari 关闭日志作为验收条件。
此结果覆盖无活动 SSH 任务的正常关闭；长任务排空、会话轮换和崩溃恢复另行验收。

## 检查

- npm test：前端现有测试及制品配置、资源混入、非法参数、资源预检回归。
- node --test tests/prepare-bundled.test.mjs：准备脚本的所有权、越界/链接拒绝、备份和回滚。
- node --test tests/portable-package.test.mjs：便携目录隔离、污染/链接拒绝、真实 ZIP 与完整性校验。
- npm run package:verify：另运行实际 Cargo 构建守卫的拒绝测试，需要 Rust 工具链。
- cargo check --manifest-path src-tauri/Cargo.toml --locked：纯客户端编译。
- cargo check --manifest-path src-tauri/Cargo.toml --locked --features bundled-backend：一体包模块编译。
- 本地协议测试使用 --features bundled-backend；进程 fixture 需要项目指定的 JDK 21。

Tauri 使用官方的 [配置合并](https://v2.tauri.app/reference/cli/) 和
[资源映射](https://v2.tauri.app/develop/resources/) 实现两份构建覆盖配置。
