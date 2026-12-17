# LinkSSH Desktop

> ADR-0009 离线配置流程已接入：表单只要求名称、地址、端口和用户名，不要求用户
> 填写凭据 UUID 或指纹。首次信任及凭据录入交互仍未实现，新配置不能直接登录。

`linkssh-desktop` 是 LinkSSH 的跨平台桌面客户端，使用 Tauri 2、React 19、
TypeScript、Vite、Tailwind CSS 4、Zustand 和 i18next 构建。

桌面端与 Java 后端位于同一个 Git 仓库，但使用独立的 npm、Cargo 和 Tauri
构建体系，不加入根 Maven Reactor。

## 目标部署模式

桌面客户端在构建时选择两种独立交付类型，详见 ADR-0010：

- 本地模式：Tauri 启动并监督安装包内置的 Java 后端，通过环回随机端口连接，
  非敏感数据由 Java 后端保存到本机 SQLite。
- 纯客户端包：只包含 React/Tauri，不包含 Java 后端、Runtime、SQLite JDBC 或
  本地后端启动代码；服务端单独部署，地址通过外部部署配置提供。

两种模式复用统一的 API Client、REST、SSE 和 WebSocket 契约，业务组件不得写死
`localhost:8080` 或远程域名。一体包只使用其本地后端；纯客户端无本地后端，
远程连接失败时不能回退本地。本地与远程数据首期不自动同步。

制品类型不能通过页面或运行时配置切换。一体包的 Endpoint 来自原生启动发现，
纯客户端的 Endpoint 来自外部服务 URL 配置，不为此新增设置页。远程服务根 URL
保留合法反向代理路径前缀，认证材料独立管理。

打包入口已固定：`npm run package:bundled` 和 `npm run package:client`，两者
拥有独立 Tauri 配置、资源清单、安装标识和 target 目录。纯客户端不编译本地后端
模块，不包含 JAR/Runtime；一体包资源缺失则预检拒绝。详见
[打包说明](packaging/README.md)，校验执行 `npm run package:check` 与
`npm run package:verify`。完整安装包运行及外部服务配置读取仍待相应教程验收。

当前已实现基于 fetch 的请求入口和主机查询、创建、完整更新与删除 API，开发环境的 /api 经 Vite 转发至
用户配置的 127.0.0.1:8081。VITE_API_BASE_URL 可显式指定非敏感服务地址。
真实主机列表已接入 Store 和侧栏，支持刷新、搜索、加载、空列表与失败提示，
并提供中英文文案；AppShell 和终端读取同一选择。构建及 Store 专项测试通过，
运行中的页面已核验空列表、刷新和语言切换。
写接口已接入新增/编辑表单；创建读取 201 JSON，更新/删除接受 204 无正文响应，
统一 HTTP 状态检查且不自动重试写入。浏览器已使用独立临时数据库验证新增、
编辑回填、更新后刷新持久化及中英文；不修改用户现有数据库。
Vite 代理仅用于开发；安装包的本地后端生命周期和 Endpoint 发现/选择尚未实现，
继续按 ADR-0005 和 PROJECT_PLAN 的 P0.4、P1.2 落地。

本地 API 的 Java 入口已实现来源检查、受限 CORS 及令牌认证，尚未接入桌面启动。
原生 LocalApiSessionToken 已由用户实现：getrandom 0.4.3 与 zeroize 1.9.2，生成
并管理 32 字节令牌，通过受控写入通道发送 LSAS/version/token 帧。cargo check
--locked 通过；七项原生测试通过，覆盖部分写入、错误保留及禁止重放。
LocalBackendProcess 已手写，启动受控 Java 子进程并发送帧，负责初始化失败及
所有权丢弃的回收。已复现并修复本机 JDK 21 对 std::fs::canonicalize 产生的
\\?\ JAR 路径报主类加载失败：直接依赖 dunce 1.0.5，以 dunce::canonicalize
解析启动路径，Cargo.lock 已同步。cargo check 及 --locked 两套原生专项全部
通过，共十三项（进程六项、启动帧七项），包含带空格路径、进程回收及隔离。
测试只启动专用 Java fixture，不访问个人数据库或密钥链。
进程对象尚未接入 run，不代表服务就绪、Endpoint 发现、前端认证或安装包已完成。
正常退出优雅关闭与有界就绪检测另行验收。

Java 就绪发送端已完成并通过十二项专项及依赖回归：所属上下文的就绪事件经
stdout 发送 LSRD/version/port 七字节帧，普通日志输出到 stderr。当前教程新增
local_backend_ready 模块，按绝对启动截止时间读取并严格校验，返回固定环回地址；
用户已新增读取模块及声明，尚未核验；现有进程对象的 stdout 仍继承，管道化与
调用方失败回收随后接入。
不能把当前 spawn 返回视为 HTTP 已可用。协议由 ADR-0005 和 PROJECT_PLAN 管控。

双制品配置已完成，纯客户端开发二进制构建通过；随后继续一体包的就绪读取
验收及统一请求层装配，纯客户端外部服务配置读取另行接入。不新增模式设置页，
现有 VITE_API_BASE_URL 仍是开发入口，远程安全链路尚未完成。

## 环境要求

- Node.js 20 或更高版本
- npm
- Rust stable MSVC 工具链
- Windows C++ Build Tools
- Microsoft Edge WebView2

## 当前工程结构

```text
linkssh-desktop/
├── src/                    # React 与 TypeScript 源码
│   ├── app/                # 应用外壳、活动栏、布局、主题与国际化
│   ├── features/           # 按业务能力纵向组织的桌面端功能
│   │   ├── agent/          # AI 助手静态会话与安全 Markdown 展示
│   │   ├── execution/      # 终端、文件树与终端外观偏好
│   │   ├── host/           # 主机查询 API、侧栏、展示类型与列表/选择状态
│   │   └── settings/       # 桌面端设置弹窗
│   ├── styles/             # Tailwind 入口与主题设计令牌
│   ├── App.tsx             # React 根组件
│   └── main.tsx            # React 入口与全局样式导入
├── tests/                  # 主机列表、写接口与 HTTP 响应处理专项测试
├── src-tauri/              # Tauri 原生端工程
│   ├── capabilities/       # Tauri 权限能力声明
│   ├── icons/              # 桌面应用图标
│   ├── src/lib.rs          # Tauri 应用配置与命令注册
│   ├── src/main.rs         # Windows 桌面进程入口
│   ├── Cargo.toml          # Rust 依赖配置
│   └── tauri.conf.json     # Tauri 应用配置
├── index.html              # Vite HTML 入口
├── package.json            # npm 脚本与前端依赖
├── tsconfig.json           # TypeScript 配置
└── vite.config.ts          # Vite 与 Tauri 开发配置
```

前端按业务能力纵向组织，避免形成全局 `components`、`stores`、`types` 大杂烩。
只有真正跨多个业务功能复用的组件或类型，才提升到共享目录。

当前主机数据来自后端 `/api/hosts`，`host.store.ts` 在内存中保存列表、选择及加载
状态。加载失败保留最近成功的列表，只展示安全状态码和本地化文案，不回退演示
数据。`host.fixtures.ts` 保留为历史示例，不再被主机侧栏或终端使用。
配置存在不代表 SSH 已连接，列表中的配置初始统一显示“未连接”。

不为尚不存在的职责提前创建空目录或空文件。

## 当前界面范围

- 顶部：当前连接、主题、语言和面板显隐控制
- 左侧：ActivityBar、主机列表及本地文件/SFTP 演示树
- 中间：跟随主题和终端偏好的终端视觉占位，不执行命令
- 右侧：AI 助手静态会话、安全 Markdown 和输入区，不调用模型
- 主机选择：使用 Zustand 同步真实列表选择与终端标题，不自动建立 SSH 会话
- 布局：左右面板支持显隐和有边界的拖拽调整宽度
- 设置：支持主题、语言、终端字体和字号，本地仅保存非敏感偏好

当前前端已具备离线配置查询、新增/编辑表单，真实写入链路已在隔离环境验收；尚未提供删除
界面、真实文件访问、SSH 会话交互、凭据管理或 Agent 调用。终端仅展示未连接提示，不再输出模拟命令；
文件树和 AI 会话仍为教程演示数据。

## 安装依赖

```powershell
npm install
```

## Web 构建

```powershell
npm run build
```

## 主机 API 与列表专项测试

```powershell
npm test
```

使用 Node 内置测试运行器与既有 Vite 加载器，不新增依赖。模拟 HTTP 响应验证
加载去重、选择同步、失败恢复，以及写接口 JSON 正文、204、HTTP/网络失败与
取消信号传播，不访问用户数据库或系统密钥链。

## Rust 检查

```powershell
Set-Location src-tauri
cargo check
```

## 启动桌面应用

```powershell
npm run tauri dev
```

## 安全边界

- Tauri Capability 必须遵循最小权限原则。
- 前端不得直接获得不受控的 Shell、文件系统或凭据访问能力。
- 远程执行、风险判断和凭据管理必须通过 LinkSSH 后端公开 API 完成。
- 密码、私钥和口令仅允许在受控录入控件及一次提交中短期存在，不进入全局 Store、
  持久化状态、日志或本地存储，不读取已存秘密回填。提交/关闭后清空控件并释放
  引用，不承诺 WebView 字符串可可靠清零；入口保护与传输要求见 ADR-0009。
- React 与 Tauri 不得直接访问 SQLite；本地数据库由 Java 后端独占管理。
- 本地后端只能监听环回随机端口，并使用不落盘的短生命周期会话认证。
- 本地后端进程必须由 Tauri 原生端启动、监测并在应用退出时优雅关闭。
