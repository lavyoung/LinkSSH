//! 原生终端连接登记、任务结果和关闭等待，不保存 SSH 业务状态。
//! @author lavyoung
//! @version 0.1.0

use crate::terminal_connection::{
    DeliveryKind, TerminalConnection, TerminalPacket, TerminalSender,
};
use crate::terminal_websocket::TerminalWebSocket;
use futures_util::FutureExt;
use futures_util::future::{BoxFuture, Shared, join_all};
use serde::Serialize;
use std::backtrace::Backtrace;
use std::collections::HashMap;
use std::future::Future;
use std::io;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;
use tauri::ipc::Channel;
use tokio::sync::{Semaphore, watch};
use tokio::time::timeout;
use tokio_tungstenite::tungstenite::Message;
use uuid::Uuid;

#[cfg(test)]
#[path = "terminal_connections_test.rs"]
mod tests;

/// 原生桥接的独立保护限额，不代替服务端的终端容量配置。
const CAPACITY: usize = 32;
const CLOSE_WAIT: Duration = Duration::from_secs(15);

type Completion = Shared<BoxFuture<'static, Result<(), TerminalFailure>>>;

/// IPC 只返回稳定错误码与可选诊断标识，不包含底层异常正文。
/// @author lavyoung
/// @version 0.1.0
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct TerminalFailure {
    code: &'static str,
    error_id: Option<String>,
}

impl TerminalFailure {
    pub(crate) fn rejected() -> Self {
        Self::known("LOCAL_API.REQUEST_REJECTED")
    }

    fn known(code: &'static str) -> Self {
        Self {
            code,
            error_id: None,
        }
    }

    /// 最终诊断边界；只记录分类与边界调用栈，绝不格式化原始异常。
    pub(crate) fn record(raw: &io::Error, operation: &'static str) -> Self {
        let error_id = Uuid::new_v4().to_string();
        let trace = Backtrace::force_capture().to_string();
        let trace: String = trace
            .lines()
            .take(40)
            .collect::<Vec<_>>()
            .join("\n")
            .chars()
            .take(8192)
            .collect();

        eprintln!(
            "Terminal failure; errorId={error_id}; operation={operation}; kind={:?}; boundaryTrace:\n{trace}",
            raw.kind()
        );

        Self {
            code: "EXECUTION.TERMINAL_FAILED",
            error_id: Some(error_id),
        }
    }
}

/// 发送入口与同一个实际任务的共享完成结果。
/// @author lavyoung
/// @version 0.1.0
#[derive(Clone)]
struct Entry {
    sender: TerminalSender,
    completion: Completion,
}

/// 唯一原生登记表；锁只用于短时登记，不跨网络和关闭等待。
/// @author lavyoung
/// @version 0.1.0
#[derive(Clone)]
pub(crate) struct TerminalConnections {
    entries: Arc<Mutex<HashMap<String, Entry>>>,
    slots: Arc<Semaphore>,
    stopping: watch::Sender<bool>,
}

impl TerminalConnections {
    pub(crate) fn new() -> Self {
        let (stopping, _) = watch::channel(false);
        Self {
            entries: Arc::new(Mutex::new(HashMap::new())),
            slots: Arc::new(Semaphore::new(CAPACITY)),
            stopping,
        }
    }

    /// 先占额再执行可信握手，失败或停机时许可随 future 释放。
    pub(crate) async fn open<F>(
        &self,
        events: Channel<TerminalPacket>,
        connect: F,
    ) -> Result<String, TerminalFailure>
    where
        F: Future<Output=io::Result<TerminalWebSocket>>,
    {
        let mut stopping = self.stopping.subscribe();
        let permit = {
            let mut entries = self.lock();
            Self::reap(&mut entries);

            if *stopping.borrow() {
                return Err(unavailable());
            }
            if entries.len() >= CAPACITY {
                return Err(capacity());
            }
            self.slots
                .clone()
                .try_acquire_owned()
                .map_err(|_| capacity())?
        };

        let socket = tokio::select! {
            biased;
            _ = stopping.changed() => return Err(unavailable()),
            result = connect => result.map_err(|raw| {
                match raw.kind() {
                    io::ErrorKind::InvalidInput => TerminalFailure::known("REQUEST.INVALID"),
                    io::ErrorKind::Unsupported =>
                        TerminalFailure::known("EXECUTION.CLIENT_UNAVAILABLE"),
                    _ => TerminalFailure::record(&raw, "connect"),
                }
            })?,
        };

        let (connection, sender) = TerminalConnection::new(socket, events, permit);
        let mut entries = self.lock();
        Self::reap(&mut entries);

        // 关闭可能恰好发生在握手成功后，仍在同一把登记锁下判定。
        if *self.stopping.borrow() {
            return Err(unavailable());
        }
        if entries.len() >= CAPACITY {
            return Err(capacity());
        }

        let id = Uuid::new_v4().to_string();
        let task = tauri::async_runtime::spawn(async move {
            connection
                .run()
                .await
                .map_err(|raw| TerminalFailure::record(&raw, "run"))
        });

        // Shared 共享同一 JoinHandle 的结果，不再启动一个关闭任务。
        let completion = async move {
            task.await
                .unwrap_or_else(|raw| Err(TerminalFailure::record(&io::Error::other(raw), "join")))
        }
            .boxed()
            .shared();

        entries.insert(id.clone(), Entry { sender, completion });
        Ok(id)
    }

    pub(crate) async fn send(&self, id: &str, message: Message) -> Result<(), TerminalFailure> {
        let entry = self.entry(id)?;
        match entry.sender.send(message).await {
            Ok(()) => Ok(()),
            Err(raw) => self.failed_operation(&entry, raw, "send").await,
        }
    }

    pub(crate) async fn consumed(
        &self,
        id: &str,
        kind: DeliveryKind,
        delivery: &str,
    ) -> Result<(), TerminalFailure> {
        let entry = self.entry(id)?;
        match entry.sender.consumed(kind, delivery).await {
            Ok(()) => Ok(()),
            Err(raw) => self.failed_operation(&entry, raw, "consumed").await,
        }
    }

    /// 并发关闭共享完成结果；超时保留条目，不提前释放实际连接。
    pub(crate) async fn close(&self, id: &str) -> Result<(), TerminalFailure> {
        let entry = self.lock().get(id).cloned();
        let Some(entry) = entry else {
            return Ok(());
        };
        entry.sender.request_close();

        let result = timeout(CLOSE_WAIT, entry.completion.clone())
            .await
            .map_err(|_| close_pending())?;
        self.lock().remove(id);
        result
    }

    /// 窗口销毁时立即停止接入，同时通知握手和现有连接。
    pub(crate) fn stop(&self) {
        let entries = self.lock();
        self.stopping.send_replace(true);
        for entry in entries.values() {
            entry.sender.request_close();
        }
    }

    /// 全部连接共享十五秒预算，之后才由桌面装配关闭 Java。
    pub(crate) async fn shutdown(&self) -> Result<(), TerminalFailure> {
        self.stop();
        let completions: Vec<_> = self
            .lock()
            .values()
            .map(|entry| entry.completion.clone())
            .collect();

        let result = timeout(CLOSE_WAIT, async {
            let results = join_all(completions).await;
            // 包括尚在握手的接入：只有 future 退出才归还许可。
            let _all = self
                .slots
                .clone()
                .acquire_many_owned(CAPACITY as u32)
                .await
                .map_err(|_| unavailable())?;
            results
                .into_iter()
                .collect::<Result<Vec<_>, _>>()
                .map(|_| ())
        })
            .await
            .map_err(|_| close_pending());

        Self::reap(&mut self.lock());
        result?
    }

    fn entry(&self, id: &str) -> Result<Entry, TerminalFailure> {
        if id.len() != 36 {
            return Err(unavailable());
        }
        self.lock().get(id).cloned().ok_or_else(unavailable)
    }

    async fn failed_operation(
        &self,
        entry: &Entry,
        raw: io::Error,
        operation: &'static str,
    ) -> Result<(), TerminalFailure> {
        match raw.kind() {
            io::ErrorKind::InvalidInput => {
                return Err(TerminalFailure::known("REQUEST.INVALID"));
            }
            io::ErrorKind::WouldBlock => {
                // 拒绝排队不代表允许重放，调用方不得自动重试终端输入。
                return Err(TerminalFailure::known("EXECUTION.TERMINAL_FAILED"));
            }
            io::ErrorKind::NotConnected => return Err(unavailable()),
            _ => {}
        }

        entry.sender.request_close();
        match timeout(CLOSE_WAIT, entry.completion.clone()).await {
            Ok(Err(failure)) => Err(failure),
            Ok(Ok(())) => Err(TerminalFailure::record(&raw, operation)),
            Err(_) => Err(close_pending()),
        }
    }

    fn reap(entries: &mut HashMap<String, Entry>) {
        entries.retain(|_, entry| entry.completion.clone().now_or_never().is_none());
    }

    fn lock(&self) -> MutexGuard<'_, HashMap<String, Entry>> {
        self.entries.lock().unwrap_or_else(|poisoned| {
            // 继续保留清理所有权；中毒后禁止新接入。
            self.stopping.send_replace(true);
            eprintln!("Terminal registry lock poisoned; stopping connections");
            let entries = poisoned.into_inner();
            for entry in entries.values() {
                entry.sender.request_close();
            }
            entries
        })
    }
}

fn unavailable() -> TerminalFailure {
    TerminalFailure::known("EXECUTION.TERMINAL_NOT_AVAILABLE")
}

fn capacity() -> TerminalFailure {
    TerminalFailure::known("EXECUTION.TERMINAL_CAPACITY_EXCEEDED")
}

fn close_pending() -> TerminalFailure {
    eprintln!("Terminal close wait expired; unfinished entries remain registered");
    TerminalFailure::known("EXECUTION.TERMINAL_FAILED")
}

/// 打开已经由 HTTP 创建的终端数据连接，不接收任意网络地址。
#[tauri::command]
pub(crate) async fn open_terminal_stream<R: tauri::Runtime>(
    window: tauri::WebviewWindow<R>,
    endpoint: tauri::State<'_, crate::backend_endpoint::BackendEndpoint>,
    connections: tauri::State<'_, TerminalConnections>,
    terminal_id: String,
    events: tauri::ipc::Channel<TerminalPacket>,
) -> Result<String, TerminalFailure> {
    crate::require_main_window(&window).map_err(|_| TerminalFailure::rejected())?;
    connections
        .open(
            events,
            crate::connect_terminal_websocket(&window, endpoint.inner(), &terminal_id),
        )
        .await
}

/// 页面只能提交有界控制正文或完整协议二进制帧。
/// @author lavyoung
/// @version 0.1.0
#[derive(serde::Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase", deny_unknown_fields)]
pub(crate) enum TerminalMessage {
    Control { text: String },
    Input { bytes: Vec<u8> },
}

#[tauri::command]
pub(crate) async fn send_terminal_message<R: tauri::Runtime>(
    window: tauri::WebviewWindow<R>,
    connections: tauri::State<'_, TerminalConnections>,
    connection_id: String,
    message: TerminalMessage,
) -> Result<(), TerminalFailure> {
    crate::require_main_window(&window).map_err(|_| TerminalFailure::rejected())?;
    let message = match message {
        TerminalMessage::Control { text } => Message::Text(text.into()),
        TerminalMessage::Input { bytes } => Message::Binary(bytes.into()),
    };
    connections.send(&connection_id, message).await
}

/// 只确认 IPC 已被页面消费，不替代远端 OUTPUT_ACK。
#[tauri::command]
pub(crate) async fn consume_terminal_delivery<R: tauri::Runtime>(
    window: tauri::WebviewWindow<R>,
    connections: tauri::State<'_, TerminalConnections>,
    connection_id: String,
    kind: DeliveryKind,
    delivery: String,
) -> Result<(), TerminalFailure> {
    crate::require_main_window(&window).map_err(|_| TerminalFailure::rejected())?;
    connections.consumed(&connection_id, kind, &delivery).await
}

/// 等待原生任务退出，不在此删除 Java 终端。
#[tauri::command]
pub(crate) async fn close_terminal_stream<R: tauri::Runtime>(
    window: tauri::WebviewWindow<R>,
    connections: tauri::State<'_, TerminalConnections>,
    connection_id: String,
) -> Result<(), TerminalFailure> {
    crate::require_main_window(&window).map_err(|_| TerminalFailure::rejected())?;
    connections.close(&connection_id).await
}
