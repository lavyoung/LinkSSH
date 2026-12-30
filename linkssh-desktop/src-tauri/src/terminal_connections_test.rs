//! 原生终端登记与真实 Tauri IPC 边界检查，网络只连接本测试创建的对端。
//! @author lavyoung
//! @version 0.1.0

use super::*;
use crate::backend_endpoint::BackendEndpoint;
use futures_util::{SinkExt, StreamExt};
use serde_json::Value;
use tauri::ipc::InvokeResponseBody;
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{mpsc, oneshot};
use tokio_tungstenite::accept_hdr_async;
use tokio_tungstenite::tungstenite::handshake::server::{Request, Response};
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::http::header::SEC_WEBSOCKET_PROTOCOL;

type Peer = tokio_tungstenite::WebSocketStream<TcpStream>;

/// 经过与生产相同注册表的 Tauri 应用，不启动 Java 或真实 WebView。
fn ipc_app(owner: TerminalConnections) -> tauri::App<tauri::test::MockRuntime> {
    tauri::test::mock_builder()
        .manage(owner)
        .manage(endpoint("127.0.0.1:41321".parse().unwrap()))
        .invoke_handler(crate::desktop_commands())
        .build(tauri::test::mock_context(tauri::test::noop_assets()))
        .unwrap()
}

fn window(
    app: &tauri::App<tauri::test::MockRuntime>,
    label: &str,
) -> tauri::WebviewWindow<tauri::test::MockRuntime> {
    tauri::WebviewWindowBuilder::new(app, label, Default::default())
        .build()
        .unwrap()
}

fn invoke(
    window: &tauri::WebviewWindow<tauri::test::MockRuntime>,
    command: &str,
    arguments: Value,
) -> Result<Value, Value> {
    tauri::test::get_ipc_response(
        window,
        tauri::webview::InvokeRequest {
            cmd: command.to_owned(),
            callback: tauri::ipc::CallbackFn(0),
            error: tauri::ipc::CallbackFn(1),
            url: "http://tauri.localhost".parse().unwrap(),
            body: tauri::ipc::InvokeBody::Json(arguments),
            headers: Default::default(),
            invoke_key: tauri::test::INVOKE_KEY.to_owned(),
        },
    )
        .map(|body| body.deserialize::<Value>().unwrap())
}

#[test]
fn registered_commands_reject_a_non_main_window_before_network_access() {
    let owner = TerminalConnections::new();
    let app = ipc_app(owner.clone());
    let secondary = window(&app, "secondary");

    for (command, arguments) in [
        (
            "open_terminal_stream",
            serde_json::json!({
                "terminalId": "e5884b1c-630e-47bb-9a77-3ab73051f2e3",
                "events": "__CHANNEL__:12"
            }),
        ),
        (
            "send_terminal_message",
            serde_json::json!({
                "connectionId": "e5884b1c-630e-47bb-9a77-3ab73051f2e3",
                "message": {"kind": "control", "text": "{}"}
            }),
        ),
        (
            "consume_terminal_delivery",
            serde_json::json!({
                "connectionId": "e5884b1c-630e-47bb-9a77-3ab73051f2e3",
                "kind": "output",
                "delivery": "1"
            }),
        ),
        (
            "close_terminal_stream",
            serde_json::json!({
                "connectionId": "e5884b1c-630e-47bb-9a77-3ab73051f2e3"
            }),
        ),
    ] {
        assert_eq!(
            invoke(&secondary, command, arguments).unwrap_err(),
            serde_json::json!({
                "code": "LOCAL_API.REQUEST_REJECTED",
                "errorId": null
            }),
            "{command}"
        );
    }

    assert!(owner.lock().is_empty());
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    tauri::async_runtime::block_on(owner.shutdown()).unwrap();
}

#[test]
fn registered_open_fails_closed_without_the_distribution_authentication() {
    let owner = TerminalConnections::new();
    let app = ipc_app(owner.clone());
    let main = window(&app, "main");

    let response = invoke(
        &main,
        "open_terminal_stream",
        serde_json::json!({
            "terminalId": "e5884b1c-630e-47bb-9a77-3ab73051f2e3",
            "events": "__CHANNEL__:12"
        }),
    )
        .unwrap_err();

    #[cfg(feature = "bundled-backend")]
    {
        // 未装配本地进程，不能伪造认证、跳过握手校验或回退远程。
        assert_eq!(response["code"], "EXECUTION.TERMINAL_FAILED");
        Uuid::parse_str(response["errorId"].as_str().unwrap()).unwrap();
    }
    #[cfg(not(feature = "bundled-backend"))]
    {
        assert_eq!(response["code"], "EXECUTION.CLIENT_UNAVAILABLE");
        assert!(response["errorId"].is_null());
    }

    assert!(owner.lock().is_empty());
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    tauri::async_runtime::block_on(owner.shutdown()).unwrap();
}

#[test]
fn registered_send_consume_and_close_drive_the_owned_real_socket() {
    let owner = TerminalConnections::new();
    let app = ipc_app(owner.clone());
    let main = window(&app, "main");
    let (socket, mut peer) = tauri::async_runtime::block_on(pair());
    let (events, mut received) = channel();
    let id = tauri::async_runtime::block_on(owner.open(events, async { Ok(socket) })).unwrap();

    tauri::async_runtime::block_on(async {
        peer.send(Message::Text("{\"type\":\"READY\"}".into()))
            .await
            .unwrap();
    });
    let packet = tauri::async_runtime::block_on(async {
        timeout(Duration::from_secs(2), received.recv())
            .await
            .unwrap()
            .unwrap()
    });
    assert_eq!(
        invoke(
            &main,
            "consume_terminal_delivery",
            serde_json::json!({
                "connectionId": id,
                "kind": "control",
                "delivery": packet["delivery"]
            })
        )
            .unwrap(),
        Value::Null
    );

    let bytes = vec![1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 3];
    assert_eq!(
        invoke(
            &main,
            "send_terminal_message",
            serde_json::json!({
                "connectionId": id,
                "message": {"kind": "input", "bytes": bytes}
            })
        )
            .unwrap(),
        Value::Null
    );
    tauri::async_runtime::block_on(async {
        let message = timeout(Duration::from_secs(2), peer.next())
            .await
            .unwrap()
            .unwrap()
            .unwrap();
        assert_eq!(message, Message::Binary(bytes.into()));
    });

    let peer_closed = tauri::async_runtime::spawn(async move {
        close_peer(&mut peer).await;
    });
    assert_eq!(
        invoke(
            &main,
            "close_terminal_stream",
            serde_json::json!({
                "connectionId": id
            })
        )
            .unwrap(),
        Value::Null
    );
    tauri::async_runtime::block_on(peer_closed).unwrap();

    assert!(owner.lock().is_empty());
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    tauri::async_runtime::block_on(owner.shutdown()).unwrap();
}

#[test]
fn registered_commands_reject_unknown_message_fields_and_return_stable_missing_connection_errors() {
    let owner = TerminalConnections::new();
    let app = ipc_app(owner.clone());
    let main = window(&app, "main");

    let malformed = invoke(
        &main,
        "send_terminal_message",
        serde_json::json!({
            "connectionId": "unknown",
            "message": {"kind": "control", "text": "{}", "url": "http://other.invalid"}
        }),
    )
        .unwrap_err();
    assert!(malformed.as_str().unwrap().contains("unknown field"));

    for (command, arguments) in [
        (
            "send_terminal_message",
            serde_json::json!({
                "connectionId": "unknown", "message": {"kind": "control", "text": "{}"}
            }),
        ),
        (
            "consume_terminal_delivery",
            serde_json::json!({
                "connectionId": "unknown", "kind": "output", "delivery": "1"
            }),
        ),
    ] {
        assert_eq!(
            invoke(&main, command, arguments).unwrap_err(),
            serde_json::json!({
                "code": "EXECUTION.TERMINAL_NOT_AVAILABLE", "errorId": null
            })
        );
    }
    assert_eq!(
        invoke(
            &main,
            "close_terminal_stream",
            serde_json::json!({
                "connectionId": "unknown"
            })
        )
            .unwrap(),
        Value::Null
    );
    tauri::async_runtime::block_on(owner.shutdown()).unwrap();
}

async fn pair() -> (TerminalWebSocket, Peer) {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    let server = tokio::spawn(async move {
        let (socket, _) = listener.accept().await.unwrap();
        accept_hdr_async(socket, |_: &Request, mut response: Response| {
            response.headers_mut().insert(
                SEC_WEBSOCKET_PROTOCOL,
                HeaderValue::from_static("linkssh.terminal.v1"),
            );
            Ok(response)
        })
            .await
            .unwrap()
    });
    let endpoint = endpoint(address);
    let socket = crate::terminal_websocket::connect(
        &endpoint,
        "e5884b1c-630e-47bb-9a77-3ab73051f2e3",
        "http://localhost:1420",
        None,
    )
        .await
        .unwrap();
    (socket, server.await.unwrap())
}

fn channel() -> (Channel<TerminalPacket>, mpsc::Receiver<Value>) {
    let (sender, receiver) = mpsc::channel(8);
    let events = Channel::new(move |body: InvokeResponseBody| {
        match body {
            InvokeResponseBody::Json(json) => sender
                .try_send(serde_json::from_str(&json).unwrap())
                .unwrap(),
            _ => panic!("Expected JSON"),
        }
        Ok(())
    });
    (events, receiver)
}

async fn close_peer(peer: &mut Peer) {
    assert!(matches!(
        peer.next().await.unwrap().unwrap(),
        Message::Close(_)
    ));
    peer.flush().await.unwrap();
}

#[tokio::test]
async fn opening_connections_share_capacity_and_shutdown_cancels_all_handshakes() {
    let owner = TerminalConnections::new();
    let mut opens = Vec::new();
    for _ in 0..CAPACITY {
        let pending_owner = owner.clone();
        opens.push(tokio::spawn(async move {
            pending_owner
                .open(channel().0, std::future::pending())
                .await
        }));
    }
    timeout(Duration::from_secs(2), async {
        while owner.slots.available_permits() != 0 {
            tokio::task::yield_now().await;
        }
    })
        .await
        .unwrap();
    let failure = owner
        .open(channel().0, std::future::pending())
        .await
        .unwrap_err();
    assert_eq!(failure.code, "EXECUTION.TERMINAL_CAPACITY_EXCEEDED");
    owner.shutdown().await.unwrap();
    for pending in opens {
        assert_eq!(
            pending.await.unwrap().unwrap_err().code,
            "EXECUTION.TERMINAL_NOT_AVAILABLE"
        );
    }
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    assert!(owner.lock().is_empty());
}

#[tokio::test]
async fn actual_bytes_and_receipts_flow_through_the_registered_sender() {
    let owner = TerminalConnections::new();
    let (socket, mut peer) = pair().await;
    let (events, mut packets) = channel();
    let id = owner.open(events, async { Ok(socket) }).await.unwrap();
    peer.send(Message::Text("{\"type\":\"READY\"}".into()))
        .await
        .unwrap();
    let packet = timeout(Duration::from_secs(2), packets.recv())
        .await
        .unwrap()
        .unwrap();
    owner
        .consumed(
            &id,
            DeliveryKind::Control,
            packet["delivery"].as_str().unwrap(),
        )
        .await
        .unwrap();
    let input = vec![1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 3];
    owner
        .send(&id, Message::Binary(input.clone().into()))
        .await
        .unwrap();
    assert_eq!(
        peer.next().await.unwrap().unwrap(),
        Message::Binary(input.into())
    );

    let first_owner = owner.clone();
    let first_id = id.clone();
    let first = tokio::spawn(async move { first_owner.close(&first_id).await });
    assert!(matches!(
        peer.next().await.unwrap().unwrap(),
        Message::Close(_)
    ));
    assert_eq!(owner.slots.available_permits(), CAPACITY - 1);
    assert!(owner.lock().contains_key(&id));
    assert!(!first.is_finished());
    let second_owner = owner.clone();
    let second_id = id.clone();
    let second = tokio::spawn(async move { second_owner.close(&second_id).await });
    tokio::task::yield_now().await;
    assert!(!second.is_finished());
    peer.flush().await.unwrap();
    first.await.unwrap().unwrap();
    second.await.unwrap().unwrap();
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    assert!(owner.lock().is_empty());
    owner.shutdown().await.unwrap();
}

#[tokio::test]
async fn handshake_failure_releases_admission_and_exposes_only_a_diagnostic_id() {
    let owner = TerminalConnections::new();
    let failure = owner
        .open(channel().0, async {
            Err(io::Error::other("SIMULATED_SECRET_DO_NOT_EXPOSE"))
        })
        .await
        .unwrap_err();
    assert_eq!(failure.code, "EXECUTION.TERMINAL_FAILED");
    Uuid::parse_str(failure.error_id.as_ref().unwrap()).unwrap();
    assert!(
        !serde_json::to_string(&failure)
            .unwrap()
            .contains("SIMULATED_SECRET")
    );
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    assert!(owner.lock().is_empty());
    owner.shutdown().await.unwrap();
}

#[tokio::test]
async fn shutdown_wins_over_a_concurrently_completed_handshake() {
    let owner = TerminalConnections::new();
    let (socket, _peer) = pair().await;
    let (ready, waiting) = oneshot::channel();
    let pending_owner = owner.clone();
    let opening = tokio::spawn(async move {
        pending_owner
            .open(channel().0, async { Ok(waiting.await.unwrap()) })
            .await
    });
    timeout(Duration::from_secs(2), async {
        while owner.slots.available_permits() == CAPACITY {
            tokio::task::yield_now().await;
        }
    })
        .await
        .unwrap();
    owner.stop();
    let _ = ready.send(socket);
    assert_eq!(
        opening.await.unwrap().unwrap_err().code,
        "EXECUTION.TERMINAL_NOT_AVAILABLE"
    );
    owner.shutdown().await.unwrap();
    assert!(owner.lock().is_empty());
    assert_eq!(owner.slots.available_permits(), CAPACITY);
}

#[tokio::test]
async fn old_native_ids_cannot_send_to_a_replacement_connection() {
    let owner = TerminalConnections::new();
    let (socket, mut peer) = pair().await;
    let (old_events, _old_packets) = channel();
    let old = owner.open(old_events, async { Ok(socket) }).await.unwrap();
    let closed_owner = owner.clone();
    let old_copy = old.clone();
    let closed = tokio::spawn(async move { closed_owner.close(&old_copy).await });
    close_peer(&mut peer).await;
    closed.await.unwrap().unwrap();

    let (socket, mut peer) = pair().await;
    let (new_events, _new_packets) = channel();
    let new_id = owner.open(new_events, async { Ok(socket) }).await.unwrap();
    assert_ne!(old, new_id);
    assert_eq!(
        owner
            .send(&old, Message::Text("old".into()))
            .await
            .unwrap_err()
            .code,
        "EXECUTION.TERMINAL_NOT_AVAILABLE"
    );
    owner.close(&old).await.unwrap();
    owner
        .send(&new_id, Message::Text("new".into()))
        .await
        .unwrap();
    assert_eq!(
        peer.next().await.unwrap().unwrap(),
        Message::Text("new".into())
    );
    let closed_owner = owner.clone();
    let closed = tokio::spawn(async move { closed_owner.close(&new_id).await });
    close_peer(&mut peer).await;
    closed.await.unwrap().unwrap();
    owner.shutdown().await.unwrap();
}

#[tokio::test]
async fn one_runtime_fault_has_one_shared_error_id_for_multiple_waiters() {
    let owner = TerminalConnections::new();
    let (socket, mut peer) = pair().await;
    let (events, _packets) = channel();
    let id = owner.open(events, async { Ok(socket) }).await.unwrap();
    let entry = owner.entry(&id).unwrap();
    let output = || Message::Binary(vec![0; 13].into());
    peer.send(output()).await.unwrap();
    peer.send(output()).await.unwrap();
    let (first, second) = tokio::join!(entry.completion.clone(), entry.completion.clone());
    let first = first.unwrap_err();
    let second = second.unwrap_err();
    assert_eq!(first.error_id, second.error_id);
    assert!(first.error_id.is_some());
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    let _ = owner.close(&id).await;
    owner.shutdown().await.unwrap();
}

#[tokio::test]
async fn cancelling_a_close_waiter_keeps_the_task_owned_until_it_really_exits() {
    let owner = TerminalConnections::new();
    let (socket, mut peer) = pair().await;
    let (events, _received) = channel();
    let id = owner.open(events, async { Ok(socket) }).await.unwrap();
    let waiting_owner = owner.clone();
    let waiting_id = id.clone();
    let waiting = tokio::spawn(async move { waiting_owner.close(&waiting_id).await });

    assert!(matches!(
        peer.next().await.unwrap().unwrap(),
        Message::Close(_)
    ));
    waiting.abort();
    assert!(waiting.await.unwrap_err().is_cancelled());
    assert!(owner.lock().contains_key(&id));
    assert_eq!(owner.slots.available_permits(), CAPACITY - 1);

    peer.flush().await.unwrap();
    owner.close(&id).await.unwrap();
    assert!(owner.lock().is_empty());
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    owner.shutdown().await.unwrap();
}

#[tokio::test]
async fn naturally_finished_entries_are_reaped_before_accepting_new_connections() {
    let owner = TerminalConnections::new();

    for _ in 0..=CAPACITY {
        let (socket, mut peer) = pair().await;
        let (events, _received) = channel();
        let id = owner.open(events, async { Ok(socket) }).await.unwrap();
        let entry = owner.entry(&id).unwrap();

        peer.close(None).await.unwrap();
        timeout(Duration::from_secs(2), entry.completion)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(owner.slots.available_permits(), CAPACITY);
        assert!(owner.lock().len() <= CAPACITY);
    }

    owner.shutdown().await.unwrap();
    assert!(owner.lock().is_empty());
}

#[tokio::test]
async fn invalid_input_is_rejected_without_destroying_an_otherwise_live_connection() {
    let owner = TerminalConnections::new();
    let (socket, mut peer) = pair().await;
    let (events, _packets) = channel();
    let id = owner.open(events, async { Ok(socket) }).await.unwrap();
    assert_eq!(
        owner
            .send(&id, Message::Text("".into()))
            .await
            .unwrap_err()
            .code,
        "REQUEST.INVALID"
    );
    owner
        .send(&id, Message::Text("valid".into()))
        .await
        .unwrap();
    assert_eq!(
        peer.next().await.unwrap().unwrap(),
        Message::Text("valid".into())
    );
    let closed_owner = owner.clone();
    let closed = tokio::spawn(async move { closed_owner.close(&id).await });
    close_peer(&mut peer).await;
    closed.await.unwrap().unwrap();
    owner.shutdown().await.unwrap();
}

#[tokio::test]
async fn a_cancelled_invoke_drops_the_opening_future_and_its_permit() {
    let owner = TerminalConnections::new();
    let (entered, waiting) = oneshot::channel();
    let opening_owner = owner.clone();
    let opening = tokio::spawn(async move {
        opening_owner
            .open(channel().0, async move {
                let _ = entered.send(());
                std::future::pending::<io::Result<TerminalWebSocket>>().await
            })
            .await
    });
    waiting.await.unwrap();
    assert_eq!(owner.slots.available_permits(), CAPACITY - 1);
    opening.abort();
    assert!(opening.await.unwrap_err().is_cancelled());
    assert_eq!(owner.slots.available_permits(), CAPACITY);
    assert!(owner.lock().is_empty());
    owner.shutdown().await.unwrap();
}

#[test]
fn ipc_message_contract_accepts_only_typed_bodies_without_target_or_headers() {
    for text in [
        r#"{"kind":"control","text":"{}"}"#,
        r#"{"kind":"input","bytes":[1,2,3]}"#,
    ] {
        serde_json::from_str::<TerminalMessage>(text).unwrap();
    }
    for text in [
        r#"{"kind":"input","bytes":[256]}"#,
        r#"{"kind":"control","text":"{}","url":"http://other.invalid"}"#,
        r#"{"kind":"control","text":"{}","headers":{}}"#,
        r#"{"kind":"ping"}"#,
    ] {
        assert!(serde_json::from_str::<TerminalMessage>(text).is_err());
    }
}

/// 两种制品都经生产 Endpoint 校验；临时配置只含合成环回地址。
fn endpoint(address: std::net::SocketAddr) -> BackendEndpoint {
    #[cfg(feature = "bundled-backend")]
    {
        BackendEndpoint::from_local(match address {
            std::net::SocketAddr::V4(value) => value,
            _ => unreachable!(),
        })
            .unwrap()
    }

    #[cfg(not(feature = "bundled-backend"))]
    {
        let directory =
            std::env::temp_dir().join(format!("linkssh-terminal-check-{}", Uuid::new_v4()));
        std::fs::create_dir(&directory).unwrap();
        let path = directory.join("connection.json");
        let result = (|| {
            let bytes = serde_json::to_vec(&serde_json::json!({
                "baseUrl": format!("http://{address}")
            }))?;
            std::fs::write(&path, bytes)?;
            BackendEndpoint::load_remote(&path)
        })();
        if path.exists() {
            std::fs::remove_file(&path).unwrap();
        }
        std::fs::remove_dir(&directory).unwrap();
        result.unwrap()
    }
}
