# LinkSSH Desktop

`linkssh-desktop` 使用 Tauri 2、React 19、TypeScript、Vite、Tailwind CSS 4、Zustand 和 i18next。与 Java 后端同仓库，使用独立
npm/Cargo 构建体系，不加入 Maven Reactor。

## 功能与边界

已接入真实主机列表、搜索、新建/编辑/删除、受控密码录入、服务器身份确认，以及 SSH
连接、查询和断开。配置状态与运行会话分离，不自动建立连接或恢复会话。主题、语言、终端字体和字号仅保存非敏感偏好。

中间终端仍为视觉占位，尚无键盘输入和远端输出；文件树与 AI 面板为演示内容，不执行文件操作或调用模型。后端 Shell/PTY 和终端
HTTP 生命周期可用，不代表桌面交互链路已经接通。实施范围见[项目规划](../PROJECT_PLAN.md)
，现有连接链路的证据见 [SSH 验收记录](../docs/development/ssh-connection-acceptance.md)。

原生终端桥接提供 `open_terminal_stream`、`send_terminal_message`、
`consume_terminal_delivery` 与 `close_terminal_stream` 四个主窗口命令。
页面只传服务端终端标识和有界正文，Endpoint、认证与 Origin 由原生端取得。
打开返回独立 `connectionId`，后续命令使用该标识；IPC 消费确认不能替代服务端
OUTPUT_ACK，输出仍须等待 xterm.js write 回调。每个原生实例最多接纳 32 条打开中
或运行中的连接，关闭等待不提前释放实际连接许可，不自动重试或重放终端输入。
纯客户端在远程认证未装配时拒绝打开终端，窗口退出先停止接入并等待原生任务，
再调用一体包的 Java 关闭入口；完整联合停机预算与真实窗口行为见 ADR-0016/0018。

## 工程结构

```text
linkssh-desktop
├── src/
│   ├── app/              # 布局、主题、国际化及统一 API 基础设施
│   ├── features/
│   │   ├── host/         # 主机 API、列表、选择及配置交互
│   │   ├── execution/    # SSH 运行状态、终端外观和演示文件树
│   │   ├── agent/        # 演示会话与安全 Markdown 展示
│   │   └── settings/     # 非敏感偏好设置
│   └── styles/           # Tailwind 入口与主题令牌
├── src-tauri/            # 原生 Endpoint、进程生命周期、IPC 及制品配置
├── scripts/              # 受控构建、资源准备与便携打包
├── tests/                # API、状态、组件及交付脚本验证
└── packaging/            # 打包与交付说明
```

按业务功能纵向组织；业务组件复用统一 API 请求层，不直接访问数据库、系统密钥链或任意 Shell。不为未实现职责提前创建空目录。

## 两种桌面制品

| 类型       | 后端与地址来源                                                      | 限制                                   |
|------------|---------------------------------------------------------------------|----------------------------------------|
| 一体包     | Tauri 管理随包 Java 后端，发现受控环回随机端口                      | 不接收任意远程地址，不提供模式设置     |
| 纯客户端包 | 只有 React/Tauri，从原生配置目录读取 `connection.json` 的 `baseUrl` | 没有本地后端及启动链路；失败不回退本地 |

两种制品在构建时选定，使用独立安装标识和输出目录。`bundled-backend` 条件编译隔离本地进程、令牌和就绪读取代码；共享资源配置不携带
Java 后端。纯客户端完整远程身份认证与 CSP
联合验收仍待完成，不应当作已经可用的远程安全链路。设计见 [ADR-0010](../docs/adr/0010-build-time-desktop-distributions.md)。

一体包由 Tauri 传入应用数据目录，启动 Java 并完成 stdin 初始化、stdout 就绪读取、Endpoint 发现和退出回收。普通日志不占用协议
stdout。Java/Rust 共用[合成协议样本](../docs/contracts/README.md)，样本不进入生产认证或发布资源。

纯客户端在 Windows 读取 `%APPDATA%\com.lavyoung.ai.linkssh.client\connection.json`
，配置失败终止启动，修改后重启生效，不允许前端指定任意文件路径。格式及交付命令见[打包说明](packaging/README.md)。

## 请求、状态与国际化

桌面 API 从原生 `BackendEndpoint` 获取地址，获取失败不回退。仅浏览器开发环境允许 Vite 同源代理或 `VITE_API_BASE_URL`
；路径拼接保留远程反向代理前缀，业务组件不硬编码主机地址。

一体包逐请求短期获取认证，绑定受控目标并禁止重定向，不将令牌放入
Store、日志或持久化状态。本地会话失效后禁用受保护操作并提示重启，不自动续期或重放写请求。纯客户端不使用本地会话令牌，远程认证独立实现。

主机列表加载失败保留最近成功数据，不回退演示主机。连接结果未知时禁止重放，查询或断开失败保留会话标识以便核对。配置刷新不覆盖运行会话，状态来源不确定时不继续显示在线。

删除只移除主机配置、保留凭据；客户端存在会话工作时阻止删除。该检查不能代替跨客户端服务端并发控制。密码保存结果未知时关闭弹窗后重新查询，不能直接重试。

统一请求层读取 i18next 当前语言，发送 `zh-CN` / `en-US` 的 `Accept-Language`。页面依据稳定错误 code 判断行为，未知 code
使用本地化兜底，不依赖服务端 message。密码只在受控控件和一次提交中短期存在，不进入 Store 或回填；清空控件并释放引用不保证
WebView 字符串可靠清零。

## 开发与验证

需要满足锁定依赖要求的 Node.js/npm、Rust 工具链，以及对应平台的 Tauri 构建环境。Windows 使用 MSVC、C++ Build Tools 和
WebView2；其他平台制品须独立配置与验收。

在本目录执行：

```powershell
npm ci
npm test
npm run build
cargo check --manifest-path src-tauri/Cargo.toml --locked
cargo check --manifest-path src-tauri/Cargo.toml --locked --features bundled-backend
cargo test --manifest-path src-tauri/Cargo.toml --locked --lib terminal_connections::tests
cargo test --manifest-path src-tauri/Cargo.toml --locked --features bundled-backend --lib terminal_connections::tests
```

原生桥接检查通过生产命令注册表驱动 Tauri MockRuntime，并连接测试自建的 WS 对端。
Windows/MSVC 的应用和测试程序共用 `src-tauri/windows-app-manifest.xml`，由链接器
嵌入 Common Controls v6 声明，避免测试程序启动时缺少入口点；其他平台沿用默认构建。

仅运行浏览器页面使用 `npm run dev`。Vite 的 `/api` 代理面向开发后端 `127.0.0.1:8081`；敏感入口仍需满足本地认证协议，浏览器开发不替代一体桌面联调。

Windows 一体桌面开发先准备后端和 Runtime，再启动受控配置：

```powershell
npm run prepare:bundled -- --jdk-home D:\GLOBAL_ENV\jvms\store\jdk-21.0.4
npm run tauri -- dev --config src-tauri/tauri.bundled.conf.json
```

该配置启用 `bundled-backend`，无需手动启动 `desktop-local` 后端。默认 `tauri dev` 使用纯客户端链路，需要外部服务配置。开发窗口读取最新前端源码；Java
修改后须重新准备后端资源，已有 ZIP 不随源码更新。

发布使用 `package:bundled` / `package:client`，便携 ZIP 使用 `portable:bundled` / `portable:client`
，详细步骤与输出位置见[交付说明](packaging/README.md)。

测试中的模拟 HTTP、IPC、SSR 或 Hook 回调不替代真实窗口、系统密钥链、远程 SSH 与 WebView 安全策略验证。Tauri Capability
保持最小权限；SQLite 仅由 Java 后端访问，远程执行、凭据和授权必须经过后端公开用例。
