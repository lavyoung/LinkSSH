# LinkSSH Desktop

> 一体包启动 Java 后端统一指定 `desktop-local`，不再将 Windows 写入部署
> Profile。Windows 原生进程选项仍限定在 `cfg(windows)`；凭据平台选择由后端
> 基础设施负责。当前只验证 Windows，不包含 macOS Keychain 实现或跨平台
> 制品验收。已有 ZIP/安装包不会自动更新，需通过受控打包入口重新生成。

> ADR-0009 离线配置流程已接入：表单只要求名称、地址、端口和用户名，不要求用户
> 填写凭据 UUID 或指纹。密码录入、首次信任、会话及删除交互已接入并通过代码回归，
> 新配置须完成凭据与信任配置后才能登录；1-6 的正常页面主流程与隔离异常路径已验收，
> 下一步为 1-7 Shell/PTY 和终端输入输出。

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

一体包内部的启动令牌、就绪及关闭协议定义集中于 `src-tauri/src/local_api_protocol.rs`，
仅在 bundled-backend 下编译。Java/Rust 使用[共用合成协议样本](../docs/contracts/README.md)
测试实际编解码，防止两端定义漂移；测试样本不进入桌面生产资源。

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
读取器七项真实管道专项已通过，bundled-backend 下原生测试共二十项通过；默认
纯客户端测试构建通过，本地专项被条件编译排除。现有进程对象 stdout 仍继承，
管道化和就绪等待已由用户完成，spawn 返回进程与监听地址，失败沿用所有权
回收。九项进程专项通过，含真实三十秒等待与错误就绪回收；原生三套共二十三项
通过，纯客户端编译通过。尚未接入真实 Spring 后端运行、HTTP 验证或 Tauri 生命周期。
不能把当前 spawn 返回视为 HTTP 已可用。协议由 ADR-0005 和 PROJECT_PLAN 管控。

双制品配置已完成，纯客户端开发二进制构建通过；随后继续一体包的进程就绪
装配及统一请求层装配，纯客户端外部服务配置读取另行接入。不新增模式设置页，
现有 VITE_API_BASE_URL 仍是开发入口，远程安全链路尚未完成。

当前教程为仅纯客户端编译的 remote_backend_configuration，读取原生组合根
指定 connection.json 的 baseUrl 并校验。读取器已由用户完成，七项配置专项及
双制品编译检查通过，一体包排除该测试。路径装配、统一请求层和远程认证仍未
接入。下一块共享 BackendEndpoint 只输出非敏感 baseUrl，按制品分别由本地
就绪地址或外部配置构造，已手写且双制品五项专项通过。不新增模式设置页或本地回退。

当前教程在纯客户端 lib.rs 的 setup 中读取应用配置目录 connection.json，保存
BackendEndpoint 状态并注册 get_backend_endpoint 只读命令，用户已完成，双制品
编译及 Endpoint/配置十项回归通过；真实窗口与 IPC 未实测。配置失败终止启动，
修改后重启生效；不允许前端指定任意文件路径。一体包的状态与
同名查询待其生命周期装配后接入，目前不返回占位地址。实际 app_config_dir
取决于 Tauri identifier，client 覆盖配置使用 com.lavyoung.ai.linkssh.client。

下一手写块将前端共享请求接入原生 Endpoint：桌面查询一次并缓存，错误不回退；
仅浏览器 DEV 保留同源代理或 VITE_API_BASE_URL，生产桌面以原生来源为准。
路径拼接保留远程反向代理前缀，等待地址前后检查取消。已由用户完成，新增八项
Endpoint 专项通过，前端二十八项回归与构建通过；真实桌面 IPC/服务联调尚未验收。

当前教程先为一体包进程入口增加绝对应用数据根目录参数，显式向 Java 传入
data 与 credentials 子目录，避免实际安装包读取默认开发目录。生产修改及进程
测试适配已完成，十二项进程专项及双制品编译通过，不自动迁移旧数据。
下一步在一体包 setup 使用安装资源和 app_data_dir，管理进程状态并提供同名
Endpoint 查询，RunEvent::Exit 触发回收兜底。已由用户完成，双制品编译、配置检查
及十二项打包验证通过；尚未真实启动一体包，不宣称窗口生命周期、优雅退出、
HTTP 认证或完整 Java Runtime 安装验收已完成。

原生令牌对象已构造 Zeroizing<String> 的 Bearer 请求头，令牌十项专项通过，
其中三项新增验证格式和同源性；纯客户端编译通过。仅格式化，不向前端返回、
不落盘或加入 Endpoint。下一块由进程所有者检查存活后委托取用，生产代码待手写，
进程存活检查入口已由用户完成，新增三项认证专项通过。请求传递、目标绑定及
过期处理仍待完成，未实际联调 Java HTTP 认证。

当前教程接 get_backend_authorization：主窗口从托管状态取临时认证，一体包返回
Bearer 文本，纯客户端返回 null；原生响应对象借用序列化且正常销毁清理，WebView
副本不可保证清零。原生代码已完成，双制品编译及三项序列化测试通过，真实 IPC
尚未实测。下一块前端逐请求短期获取认证、校验目标并强制 redirect:error，生产
代码已由用户完成，新增九项前端认证专项通过，npm test 共三十七项和构建通过。
禁止持久化或放入 Store/日志；当前均为模拟 IPC/HTTP，必须完成真实认证及 CSP
等联合验收后再开放敏感入口。下一块准备真实后端 JAR 和 jlink Java 21 镜像，
先做资源预检，不直接启动缺少受控 stdin 的 JAR 或运行一体包。

资源准备现已脚本化：`npm run prepare:bundled -- --jdk-home <JDK21目录>` 完成
后端构建、运行镜像生成/复用、旧资源备份和预检，详见 [打包说明](packaging/README.md)。
已实际执行两次成功，第二次复用 Runtime；脚本九项专项及全部四十六项前端测试
通过。当前资源已准备，不代表真实窗口和后端认证联合验收完成。

Windows 便携 ZIP 使用 `npm run portable:bundled` 或 `npm run portable:client`，
默认 Release，复用上述两种制品边界。输出位于各自 target 下的 portable 目录，
附带 SHA-256 与文件清单，解压运行，无需 LinkSSH 安装器。一体版携带 Java 21
Runtime，纯客户端只含桌面程序及远程连接配置示例。Windows 仍需 WebView2，
应用数据继续使用系统目录；命令和配置位置见 [便携说明](packaging/README.md#windows-便携-zip)。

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

当前前端已具备离线配置查询、新增/编辑表单、受控密码录入与服务器身份确认入口，
以及 SSH 会话连接、查询和断开按钮；侧栏、顶部栏和终端共用运行状态，不在配置中
保存在线字段。配置写入已在隔离环境验收，新的会话操作仍待真实页面与服务器联调。
尚未提供删除界面、真实文件访问、终端输入输出或 Agent 调用；文件树和 AI 会话仍为演示数据。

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

Windows 本地联调使用一体开发配置，先更新后端与 Runtime 输入：

```powershell
npm run prepare:bundled -- --jdk-home D:\GLOBAL_ENV\jvms\store\jdk-21.0.4
npm run tauri -- dev --config src-tauri/tauri.bundled.conf.json
```

该配置启用 bundled-backend，由 Tauri 启动 Java、发现环回随机端口并传递本地
会话认证；不要手动启动 desktop-local 后端绕过受控启动协议。默认共享配置不启用
本地后端，裸运行 tauri dev 会走纯客户端链路，需要已有的远程服务配置。开发窗口
使用最新前端源码，旧便携包不会随源码自动更新；发布继续使用受控 package/portable 入口。

## 安全边界

用户已确认真实测试主机保存，并以实际桌面截图确认真实 SSH 连接成功，侧栏、
顶部栏及终端显示一致。用户进一步确认重启后正常连接，重启再连接正常路径通过；
用户已进一步确认独立状态查询和显式断开均正常，正常会话生命周期验收通过；
临时主机取消删除保留、确认删除消失、刷新及取消信任后仍需再次确认均已通过用户验收。
错误密码拒绝和目标变更由隔离 SSH/HTTP/SQLite 自动化验证，未在用户服务器尝试错误密码。
运行会话不自动恢复，终端输入输出仍未接通。

主机侧栏已提供服务器身份核对与显式密码配置入口。密码配置先加载最新详情，
已有凭据不覆盖；密码只存在录入控件及一次提交所需的短期引用，不进入 Store。
保存结果未知时禁止在当前弹窗再次提交，关闭后先重新读取状态，不自动重试。
构建和 API/双语弹窗回归通过；用户已确认真实连接及取消信任主流程，其他失败映射
由自动化验证。已连接不表示终端输入输出或 AI 已接通。

会话 API、独立运行记录、操作编排及按钮已接入。连接结果未知时阻止重放，查询/
断开失败保留会话标识；配置刷新不覆盖运行记录。共用状态组件根据运行快照、操作
阶段和本地认证可用性判断显示，状态待核对时不继续显示在线。
八份相关回归 61 项及实际组件双语静态装配 26 项，合计 87 项通过，构建通过。
SSR 测试显式同步 Zustand 初始快照，不替代浏览器订阅、真实点击、原生 dialog 或
真实 SSH 联调；用户已确认连接、查询、断开、重启再连接及删除页面主流程正常。
最新会话编排/UI、主机信任 API/弹窗和删除共五份相关回归 88 项、构建通过。
1-6 当前功能范围验收完成，[验收记录](../docs/development/ssh-connection-acceptance.md)
区分真实页面反馈和隔离自动化证据；桌面负向交互并非全部逐项人工点击验证。

当前教程开始补主机删除确认。删除只移除配置、保留凭据；当前客户端仍有会话工作
时先阻止删除，提交时再次检查。删除结果未知不重放，关闭并刷新核对。该检查是
客户端交互保护，不能代替服务端跨客户端并发约束。弹窗与侧栏已写入，类型导入
遗漏已由用户修正，构建通过。删除、主机 API/Store、会话 UI 和操作编排五份回归
共 75 项通过。回调测试替换 React Hook 和原生 dialog，实际组件另做 SSR 装配
检查；用户进一步确认临时配置取消删除后保留、确认删除后消失及列表刷新正常，
删除页面主流程通过验收，不使用已有真实主机数据重复测试。

请求层统一使用 backend-language.ts 读取当前 i18next 语言，发送 zh-CN/en-US
Accept-Language；页面不逐个设置语言头。服务端 title/detail 已本地化，客户端
仍只依赖稳定 code 判断行为，错误正文不进入全局 Store 或持久化状态。

- Tauri Capability 必须遵循最小权限原则。
- 前端不得直接获得不受控的 Shell、文件系统或凭据访问能力。
- 远程执行、风险判断和凭据管理必须通过 LinkSSH 后端公开 API 完成。
- 密码、私钥和口令仅允许在受控录入控件及一次提交中短期存在，不进入全局 Store、
  持久化状态、日志或本地存储，不读取已存秘密回填。提交/关闭后清空控件并释放
  引用，不承诺 WebView 字符串可可靠清零；入口保护与传输要求见 ADR-0009。
- React 与 Tauri 不得直接访问 SQLite；本地数据库由 Java 后端独占管理。
- 本地后端只能监听环回随机端口，并使用不落盘的短生命周期会话认证。
- 本地后端进程必须由 Tauri 原生端启动、监测并在应用退出时优雅关闭。
