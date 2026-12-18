# 本地 API 协议测试样本

`local-api-protocol-v1.json` 是 Java/Rust 共用的公开合成样本，不包含实际令牌，
禁止用于运行时认证。帧采用大端序，严格读取一帧，不扫描或跳过非法字节。

| 帧 | 标识 | 独立版本 | 正文 | 长度 |
|---|---|---|---|---|
| 初始化 | LSAS | 1 | 32 字节随机令牌 | 37 字节 |
| 就绪 | LSRD | 1 | 2 字节无符号非零端口 | 7 字节 |
| 关闭 | LSSD | 1 | 无 | 5 字节 |

Authorization 是 `Bearer ` 加 64 位十六进制令牌，总长 71 字符。
Java 读取接受大小写十六进制和不区分大小写的认证方案；Rust 生成规范小写形式。
三类帧版本分别演进，不因当前都是 1 就要求同时升级。

生产定义在 Bootstrap 的包私有 `session.LocalApiProtocol` 和仅在 bundled-backend
下编译的 Rust `local_api_protocol`。Java/Rust 无法直接互引各自语言的常量，
通过实际编解码与本样本比对；已有截断、错误版本、部分写入、超时和清理测试保留。
独立样本不根据生产常量自动生成，避免协议误改后样本也随之改变。

Maven 只把本 JSON 加入测试资源，Cargo 只在测试中 include_str；它不进入
Java 应用 JAR 或桌面生产资源。协议变化时显式更新版本和样本，并同步两端验证。
