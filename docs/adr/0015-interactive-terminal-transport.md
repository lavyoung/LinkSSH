# ADR-0015：交互终端传输与消费确认

> WebSocket 仍是首版实时传输方案。[ADR-0018](0018-websocket-terminal-simplification.md)
> 收拢运行与清理职责，不改变本 ADR 的传输选择，不将 WebSocket 延期。

> 最终实施细则见 [ADR-0016](0016-terminal-stream-ownership-and-flow-control.md)：
> 流所有权、首版单块输入/输出窗口、协议确认、失败补偿及关闭预算以该细则为准。
> 本文保留传输选型与备选比较；不能把下文窗口描述解释为已支持多块滑动窗口。

- 状态：Accepted
- 日期：2026-12-14
- 决策者：LinkSSH Maintainers
- 关系：遵守 ADR-0005、ADR-0010、ADR-0014，承接教程 1-7 G

> 实施进度：用户要求继续实时终端教程，现按 HTTP 生命周期与 Servlet WebSocket
> 实时数据、受控原生桥接方向推进。Accepted 表示技术方向，不代表功能已经完成。
> 打开/关闭 HTTP 入口及 MVC 验证已完成，本步仅教学依赖声明；握手认证、身份
> 有效期、绑定超时、数据流及页面仍待实现和验证。生产代码继续由用户手写。

## 背景

Execution 已提供 SshTerminalManagement 的打开、原始字节输入、带 offset 的
输出读取、尺寸调整和关闭。该用例不依赖 HTTP 或 WebSocket。此阶段连接页面
与现有用例，不扩展平台凭据、日志平台或 Agent。

原教程采用 xterm.js 与 HTTP 轮询。LinkSSH 需结合交互、独立服务端部署、当前
Bearer 认证与有界输出选择方案。本 ADR 记录候选与推荐，尚未新增依赖或实现
传输。当前先学习两种方案共用的打开终端 HTTP 请求契约。

## 方案比较

| 维度     | HTTP 短轮询              | HTTP 长轮询                    | WebSocket                                          |
|----------|--------------------------|--------------------------------|----------------------------------------------------|
| 空闲行为 | 周期请求，即使没有输出   | 挂起读取，有输出或超时才返回   | 保持双向连接                                       |
| 输出交付 | 受轮询间隔影响           | 新数据可立即返回，但需续接请求 | 建连后连续发送，仍受网络和处理延迟影响             |
| 输入     | 独立写请求，自行保证顺序 | 同左                           | 有序输入帧，仍需有界排队和写入确认                 |
| 当前认证 | 复用现有 HTTP 请求头     | 同左                           | 浏览器原生构造器不能设置 Authorization，需额外设计 |
| 背压     | 读取位置与请求频率控制   | 同左，可接现有等待读取         | 需消费 ACK、发送窗口和队列限额                     |
| 主要成本 | 空请求和持续输出延迟     | 响应续接开销及超时治理         | 握手认证、心跳、关闭与发送并发治理                 |

长轮询不等于固定间隔短轮询。以上为架构比较，没有吞吐或延迟测量，不声称
任一方案在所有部署中绝对更快。

## 推荐方向

### 1. HTTP 管理生命周期，WebSocket 承载实时数据

推荐 HTTP 负责打开和显式关闭，WS 负责输入、输出、尺寸、消费确认和连接状态。
沿用 Spring Servlet WebSocket 与 MVC，不引入第二套 Reactive Web 技术栈、
Broker、STOMP 或 SockJS。进入实现前确认 Boot 管理版本及最小依赖。

拟定 POST /api/ssh-terminals，请求只含父 SSH 连接 sessionId 和字符尺寸
columns/rows。调用者由可信 Principal 提供，预算来自服务端配置，终端标识由
后端生成。打开成功不代表数据连接已建立或已经显示 Shell 提示符。
显式关闭拟用 DELETE /api/ssh-terminals/{terminalId}。

每条数据连接绑定一个有权使用的终端，不能用知道 UUID 代替授权；同一终端
只允许一个活动数据消费者，不同 SSH 会话可以并行。具体路由、版本帧与错误码
随对应功能实现落实，不提前创建空契约。

### 2. 保留认证边界，推荐受控原生桥接

当前 LinkSshLocalApiFilter 要求 Authorization。浏览器原生 WebSocket 构造器
只接受 URL 和子协议参数，不能照搬 fetch 的 headers。

推荐 Tauri 通过受控原生 WS 桥接，在 Upgrade 请求中设置认证头；原生客户端
还需发送部署允许的来源信息，服务端继续逐项校验环回、Host、Origin 和身份。
目标由 BackendEndpoint 解析，不接受前端任意 URL、认证值或请求头，禁止带
认证重定向。令牌不得进入 URL、子协议、日志或持久化 Store，也不能为 WS
绕过既有认证。若不采用桥接，必须先修订握手认证设计再启用入口。

桥接复用跨平台代码，新增依赖及 Capability 时验证最小权限和双制品隔离。
纯客户端不携带本地后端或本地启动令牌；远程认证未实现时明确不可用，不顺带
建设远程登录体系。握手成功不是永久授权：Bootstrap 通过入站契约提供身份
有效期/失效检查，WS 在输入、输出和超时检查中执行，过期即停止数据流和
清理终端，不续期，入站模块不得反向引用 Bootstrap 内部类型。

### 3. 消费确认与有界资源

输出保留原始字节和现有 offset/nextOffset 语义。只有 xterm.js write 回调确认
已处理后才发送消费 ACK，收到帧或调用 write 均不能提前确认。

后端分别维护交付位置和消费位置，校验 ACK 单调且不越过交付范围，再把确认
位置交给现有 read 用例。未确认窗口、IPC、输入队列和 WS 发送缓冲均须有界，
不能无限读取后再依赖 Execution 环形缓冲限制。窗口满暂停读取；ACK 与心跳
不能被阻塞读取或慢 SSH 写入占住。所有发送串行化，避免多线程直接 sendMessage。

终端正文使用二进制载荷，控制消息版本化并限制大小。Java long 偏移量不能
直接作为可能丢精度的 JavaScript Number。后续协议步骤确定具体线格式和预算，
错误复用稳定码与 I18n，不输出底层栈、输入或输出正文。

### 4. 断连与所有权

首期数据连接断开后清理其绑定终端，保留父 SSH 连接。打开成功但尚未绑定
数据连接的终端有有限等待预算，不能泄漏孤立资源。服务端依靠连接状态和
有界心跳超时回收，不只依赖页面 DELETE。

受控重连由用户明确重新打开终端，不恢复旧 Shell、不自动重放输入；旧资源
清理完成前不宣称替换成功，也不承诺撤销已开始的远端操作。正常 EOF 先处理
尾部输出和消费确认，再通知结束；网络故障可能丢失未确认尾部，应明确提示。
页面切换和组件重挂载不能隐式新建重复终端，资源所有权与 UI 订阅分开管理。

## 落地与验证

依赖装配固定为 Interfaces 直接声明 spring-websocket，Bootstrap 直接声明
spring-boot-starter-websocket，版本均继承根项目已有 Boot 依赖管理。
Interfaces 不引入容器 Starter，Bootstrap 不替代 Interfaces 声明其直接使用的
框架 API。不新增 WebFlux、STOMP Broker 或第二套服务器；本步不注册 WS 路由，
仅依赖解析和编译通过不能证明握手认证、资源回收或终端交互已完成。

1. 手写打开请求、响应及 HTTP 生命周期映射，复用现有公开用例。
2. 确认推荐后落实依赖、身份有效期及 WS 协议与生命周期。
3. 原生桥接、Endpoint 约束、有界输入和输出消费 ACK。
4. xterm.js 页面、字符尺寸测量、切换和 EOF/断连显示。
5. 真实验收 pwd、ls、方向键、Tab、Ctrl+C、top、resize、断开与重连。

测试覆盖未认证、跨调用者、未知/超限帧、越界 ACK、慢消费、并发写、身份过期、
绑定超时、正常尾部及关闭竞争，验证双制品隔离和输入不重放。
上述为待实施要求，不代表当前功能或测试已完成。

## 备选与重新评估

HTTP 长轮询可直接复用现有读取与认证，是有效备选。若桥接成本、部署网络或
实测结果不支持 WS，更新本 ADR 选择长轮询，不并行维护两套首期传输。
短轮询不作为推荐。SSE 单向推送仍需独立输入链路，本阶段不增第三套方案；
WebSocketStream 的平台支持不作为当前交付前提。

## 参考

- [MDN：WebSocket 构造器](https://developer.mozilla.org/en-US/docs/Web/API/WebSocket/WebSocket)
- [MDN：WebSocket 背压限制](https://developer.mozilla.org/en-US/docs/Web/API/WebSocket)
- [Spring：Servlet WebSocket 与发送并发](https://docs.spring.io/spring-framework/reference/web/websocket/server.html)
- [xterm.js：流控与消费回调](https://xtermjs.org/docs/guides/flowcontrol/)
