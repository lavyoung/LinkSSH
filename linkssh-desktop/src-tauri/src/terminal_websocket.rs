use crate::backend_endpoint::BackendEndpoint;
use std::io;
use std::time::Duration;
use tokio::net::TcpStream;
use tokio::time::timeout;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::http::header::{AUTHORIZATION, ORIGIN, SEC_WEBSOCKET_PROTOCOL};
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::{MaybeTlsStream, WebSocketStream, connect_async_with_config};

/// 复用服务端已经发布的终端协议，不承载认证信息。
const SUB_PROTOCOL: &str = "linkssh.terminal.v1";

/// 终端 JSON 控制消息的 UTF-8 字节上限。
pub(crate) const MAX_CONTROL_BYTES: usize = 4 * 1024;

/// 16 KiB 正文加 12 字节协议头。
pub(crate) const MAX_MESSAGE_BYTES: usize = 16 * 1024 + 12;

/// 库的写缓冲上限，不代替后续 IPC 与待输入的限额。
const MAX_WRITE_BUFFER_BYTES: usize = 64 * 1024;

/// 覆盖 DNS、TCP、TLS 和 WS Upgrade 的一次握手预算。
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);

/// 成功后由调用方持有的真实连接，不创建额外的所有者包装。
pub(crate) type TerminalWebSocket = WebSocketStream<MaybeTlsStream<TcpStream>>;

/// 使用受控 Endpoint 与终端标识进行一次握手。
///
/// origin 与 authorization 只能由原生入口提供，不能绑定前端参数。
/// 返回成功只表示握手完成，收到 READY 后才能交付输入。
///
/// 原始技术原因保留在 io::Error 内，调用边界不得直接回显或打印。
///
/// # Errors
///
/// 目标、请求头、握手、超时或子协议校验失败时返回错误。
/// 不自动重试，不跟随重定向。
pub(crate) async fn connect(
    endpoint: &BackendEndpoint,
    terminal_id: &str,
    origin: &str,
    authorization: Option<HeaderValue>,
) -> io::Result<TerminalWebSocket> {
    let url = endpoint.terminal_stream_url(terminal_id)?;

    if origin.is_empty() || origin == "null" {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Explicit application origin required",
        ));
    }

    let mut request = url
        .as_str()
        .into_client_request()
        .map_err(io::Error::other)?;

    request.headers_mut().insert(
        ORIGIN,
        HeaderValue::from_str(origin)
            .map_err(|cause| io::Error::new(io::ErrorKind::InvalidInput, cause))?,
    );

    request.headers_mut().insert(
        SEC_WEBSOCKET_PROTOCOL,
        HeaderValue::from_static(SUB_PROTOCOL),
    );

    if let Some(mut value) = authorization {
        value.set_sensitive(true);
        request.headers_mut().insert(AUTHORIZATION, value);
    }

    let config = WebSocketConfig::default()
        .read_buffer_size(MAX_MESSAGE_BYTES)
        .write_buffer_size(0)
        .max_write_buffer_size(MAX_WRITE_BUFFER_BYTES)
        .max_message_size(Some(MAX_MESSAGE_BYTES))
        .max_frame_size(Some(MAX_MESSAGE_BYTES));

    let (socket, response) = timeout(
        CONNECT_TIMEOUT,
        connect_async_with_config(request, Some(config), false),
    )
        .await
        .map_err(|cause| io::Error::new(io::ErrorKind::TimedOut, cause))?
        .map_err(io::Error::other)?;

    if response.headers().get(SEC_WEBSOCKET_PROTOCOL)
        != Some(&HeaderValue::from_static(SUB_PROTOCOL))
    {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "Terminal subprotocol was not accepted",
        ));
    }

    Ok(socket)
}
