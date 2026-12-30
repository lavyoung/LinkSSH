# 终端流 v1 控制消息

> 本 WebSocket 协议继续用于首版。运行和清理职责按
> [ADR-0018](../adr/0018-websocket-terminal-simplification.md) 收拢，复用现有 Codec，不重写协议。

本文件细化 [ADR-0016 第 4 节](../adr/0016-terminal-stream-ownership-and-flow-control.md)。
协议版本由 WebSocket 子协议 `linkssh.terminal.v1` 协商。
控制消息使用 UTF-8 JSON，单条完整消息上限为 4 KiB，分片累计同限。
数据正文格式见[二进制协议](terminal-binary-protocol.md)，实现状态见[项目规划](../../PROJECT_PLAN.md)。

## 客户端入站消息

客户端只发送 OUTPUT_ACK、RESIZE、PONG。READY、INPUT_WRITTEN、RESIZED、PING、
END 和 ERROR 由服务端发送，其字段在对应 Codec 步骤完善。
一条连接已经绑定一个终端，不通过正文重新指定终端、调用者身份、地址或超时预算。

| type       | 必需字段                     | 含义                              |
|------------|------------------------------|-----------------------------------|
| OUTPUT_ACK | nextOffset，规范十进制字符串 | xterm.js 已消费的输出前缀结束位置 |
| RESIZE     | columns、rows，JSON 整数     | 新的字符网格尺寸                  |
| PONG       | nonce，UUID 字符串           | 回应服务端当前等待中的应用层心跳  |

OUTPUT_ACK 的 nextOffset 范围为 0 至 Long.MAX_VALUE，规范形式为 `0` 或不含前导零的
正十进制 ASCII 数字串，不接受符号、空白、小数、指数或 JSON number。
客户端不得将位置转换为 JavaScript Number。Java 消息类型转换后保存 long。
格式与范围合法不代表确认可接受，流服务仍须校验当前连接、已确认位置与在途块末位置。

RESIZE 的尺寸复用 SshTerminalSize 的上下界。Codec 将平铺字段构造成尺寸对象，
流服务按实际操作顺序执行调整，允许合并尚未执行的旧尺寸，只有底层接受后才发送 RESIZED。

PONG 原样返回 PING 中的 nonce。它只关联同一连接的一次心跳，不作为认证凭证。
服务端生成小写规范 UUID，PONG 必须返回相同形式的 36 字符字符串，拒绝缩写和大写变体。
仅匹配当前待回应心跳且未过期的 PONG 才能确认存活，其他输入或 ACK 不替代 PONG。

共用示例不包含秘密。

```json
{"type":"OUTPUT_ACK","nextOffset":"3"}
```

```json
{"type":"RESIZE","columns":120,"rows":32}
```

```json
{"type":"PONG","nonce":"e5884b1c-630e-47bb-9a77-3ab73051f2e3"}
```

## 服务端正常控制消息

以下字段用于服务端正常事件。Ready 在绑定完成后创建，其他事件由流服务根据
真实用例结果或心跳调度创建。仅构造消息不代表已经发送或被客户端消费。

| type          | 必需字段                     | 含义                                          |
|---------------|------------------------------|-----------------------------------------------|
| READY         | connectionId，UUID 字符串    | 本次数据连接已完成绑定，可按窗口规则提交输入  |
| INPUT_WRITTEN | sequence，正十进制字符串     | 对应输入块已完整交给 SSH 通道                 |
| RESIZED       | columns、rows，JSON 整数     | 底层已接受的字符尺寸                          |
| PING          | nonce，小写规范 UUID 字符串  | 请求当前连接回应相同 nonce                    |
| END           | nextOffset，非负十进制字符串 | 正常 EOF 且尾部确认完成，给出最终输出字节位置 |

INPUT_WRITTEN 不表示远端命令已执行完成，RESIZED 不保证远端程序已重绘。
READY 的 connectionId 由服务端产生，用于连接代次关联，不作为认证凭证。
END 不携带未经当前读取契约提供的退出码，技术故障或未完成清理不能伪装为 END。
这些消息在 Java 内部保留 long 和 UUID，后续服务端 Codec 按本表输出线格式，
不能直接把 long 序列化为 JSON number。

服务端编码按上述固定字段构造每次调用独占的 ObjectNode，
从共享 JsonMapper 派生不可变 ObjectWriter。协议输出为紧凑 JSON，
不启用额外根节点包装，并确保尺寸仍为 JSON 整数，不修改共享 Mapper。
收发 Codec 的完整消息长度与严格 UTF-8 校验统一由 SshTerminalControlProtocol 维护，
后续 Handler 和容器的分片累计上限须使用同一协议上限。
生产落地状态与验收结果见项目规划。

## ERROR 消息契约

ERROR 只允许 type、code 和可选 errorId。错误定义使用枚举，禁止调用方传入
任意错误字符串、Throwable、异常 message 或终端正文。
现有 EXECUTION.UNEXPECTED_FAILURE 的 HTTP 文案用于 SSH 连接建立失败，
不将该语义扩张为所有终端流失败。当前 ERROR Codec 支持下列两个终端码，
当前实施状态见项目规划。

| code                        | 稳定语义                             | 引入版本 | 诊断关联                     |
|-----------------------------|--------------------------------------|----------|------------------------------|
| TERMINAL.PROTOCOL_VIOLATION | 当前连接收到违反终端协议的消息       | 0.1.0    | 可选 errorId                 |
| TERMINAL.UNEXPECTED_FAILURE | 非预期技术故障导致当前终端流无法继续 | 0.1.0    | 必须提供已记录诊断的 errorId |

未知码由客户端统一失败文案兜底，不根据 message、errorId 或枚举名字推断业务动作。
技术错误的 errorId 必须来自实际记录过原始原因的诊断边界。
构造器检查非空只能防止字段遗漏，不证明诊断已经记录，不允许自行生成 UUID 代替诊断。
同一故障的单次记录、脱敏、错误映射及客户端 I18n 由后续边界接入及测试覆盖。

```json
{"type":"ERROR","code":"TERMINAL.PROTOCOL_VIOLATION"}
```

```json
{"type":"ERROR","code":"TERMINAL.UNEXPECTED_FAILURE","errorId":"e5884b1c-630e-47bb-9a77-3ab73051f2e3"}
```

没有 errorId 时省略该字段，不输出 null 或空字符串。errorId 只用于关联故障，
不进入业务库或凭据库，不作为授权或重试依据。ERROR 仅在数据连接可写时发送，
发送不等于清理完成，不能因发送错误帧而提前释放流登记和额度。
上述字段定义不代表已接入最终诊断边界或网络发送。

## 类型与解析边界

SshTerminalClientControl 使用 sealed interface 和 OutputAck、Resize、Pong 三个 record
表达接收结果，不保留任意 Map 或可变 JSON 树。字段校验不执行 SSH 操作。

JSON Codec 负责 UTF-8、大小、对象结构、类型、必填字段、未知字段、重复字段及严格数值格式。
Codec 接收完整 WebSocket 文本，按严格 UTF-8 编码后的字节数执行 4 KiB 限制，
拒绝不可编码的代理字符。Handler 和容器仍需在组装前执行分片累计上限。
Codec 从 Spring 装配提供的 JsonMapper 派生不可变 ObjectReader，复用基础配置，
并显式启用重复字段和尾随 JSON 拒绝，不能依靠 MVC 请求处理链自动保护 WebSocket 文本。
不修改共享 Mapper 或其工厂。嵌套限制继承基础解析配置，消息本身仍受 4 KiB 上限和字段集合约束。
尺寸明确要求 JSON 整数，
nextOffset 明确要求 JSON 字符串，禁止通过宽松转换补齐格式。
规范 UUID 文本解析由 Interfaces internal.protocol.UuidText 共享，调用者适配允许大小写，
心跳 Codec 在解析后额外要求小写文本，两者保留各自的错误映射和安全语义。
消息构造器负责非负位置、非空尺寸与心跳标识。流服务负责身份、当前连接代次、
窗口、重复确认、输入顺序和心跳状态。不得因构造了合法消息就推进 read (offset)。

具体实现及验收状态只在项目规划维护。客户端 JSON 解码完成后，
仍需服务端编码、握手及 WebSocket 路由，不能把消息类型定义视为已接通数据链路。
