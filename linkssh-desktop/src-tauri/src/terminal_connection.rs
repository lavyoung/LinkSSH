//! 单条原生连接与有界 IPC 投递，不管理 SSH 业务状态。
//! @author lavyoung
//! @version 0.1.0

use crate::terminal_websocket::{MAX_CONTROL_BYTES, MAX_MESSAGE_BYTES, TerminalWebSocket};
use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;
use std::io;
use std::sync::Arc;
use std::time::Duration;
use tauri::ipc::Channel;
use tokio::sync::{OwnedSemaphorePermit, Semaphore, mpsc, oneshot, watch};
use tokio::time::{Instant, sleep_until, timeout, timeout_at};
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::protocol::frame::coding::CloseCode;

const SEND_TIMEOUT: Duration = Duration::from_secs(5);
const CONTROL_CONSUME_TIMEOUT: Duration = Duration::from_secs(10);
const OUTPUT_CONSUME_TIMEOUT: Duration = Duration::from_secs(30);
const CLOSE_TIMEOUT: Duration = Duration::from_secs(5);

/// 加上在途控制包，共不超过十六条。
const MAX_PENDING_CONTROLS: usize = 15;

/// 页面确认的 IPC 类别，与远端 OUTPUT_ACK 的业务语义分开。
/// @author lavyoung
/// @version 0.1.0
#[derive(Clone, Copy, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum DeliveryKind {
    Control,
    Output,
}

/// 通过同一 Tauri Channel 交付的有限消息，不进入普通日志。
/// @author lavyoung
/// @version 0.1.0
#[derive(Serialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub(crate) enum TerminalPacket {
    Control { delivery: String, text: String },
    Output { delivery: String, bytes: Vec<u8> },
    Closed { clean: bool },
}

/// 提交者的单块发送请求；许可保持到网络写入实际结束。
/// @author lavyoung
/// @version 0.1.0
struct WriteRequest {
    message: Message,
    deadline: Instant,
    completed: oneshot::Sender<io::Result<()>>,
    _permit: OwnedSemaphorePermit,
}

/// IPC 消费的精确确认，只有运行循环能推进对应槽。
/// @author lavyoung
/// @version 0.1.0
struct Receipt {
    kind: DeliveryKind,
    id: u64,
    completed: oneshot::Sender<io::Result<()>>,
}

/// 可克隆的有界发送入口，不持有真实 socket，也不创建后台任务。
/// @author lavyoung
/// @version 0.1.0
#[derive(Clone)]
pub(crate) struct TerminalSender {
    writes: mpsc::Sender<WriteRequest>,
    receipts: mpsc::Sender<Receipt>,
    closing: watch::Sender<bool>,
    write_slot: Arc<Semaphore>,
}

impl TerminalSender {
    /// 只接收终端数据和控制正文。
    ///
    /// 成功表示网络写入，不代表 SSH 已执行。
    pub(crate) async fn send(&self, message: Message) -> io::Result<()> {
        if *self.closing.borrow() {
            return Err(stopped());
        }

        let valid = match &message {
            Message::Text(text) => !text.is_empty() && text.len() <= MAX_CONTROL_BYTES,
            Message::Binary(bytes) => (13..=MAX_MESSAGE_BYTES).contains(&bytes.len()),
            _ => false,
        };

        if !valid {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Invalid terminal message",
            ));
        }

        let permit = self
            .write_slot
            .clone()
            .try_acquire_owned()
            .map_err(|_| busy())?;

        let (completed, waiting) = oneshot::channel();
        let deadline = Instant::now() + SEND_TIMEOUT;

        self.writes
            .try_send(WriteRequest {
                message,
                deadline,
                completed,
                _permit: permit,
            })
            .map_err(rejected)?;

        match timeout_at(deadline, waiting).await {
            Ok(Ok(result)) => result,
            Ok(Err(_)) => Err(stopped()),
            Err(failure) => {
                self.request_close();
                Err(io::Error::new(io::ErrorKind::TimedOut, failure))
            }
        }
    }

    /// 页面确认当前投递已处理。
    ///
    /// 输出必须在 xterm.js write 回调后调用。
    pub(crate) async fn consumed(&self, kind: DeliveryKind, delivery: &str) -> io::Result<()> {
        if delivery.len() > 20 || *self.closing.borrow() {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Invalid IPC receipt",
            ));
        }

        let id = delivery
            .parse::<u64>()
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "Invalid IPC receipt"))?;

        if id == 0 || id.to_string() != delivery {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Invalid IPC receipt",
            ));
        }

        let (completed, waiting) = oneshot::channel();

        self.receipts
            .try_send(Receipt {
                kind,
                id,
                completed,
            })
            .map_err(rejected)?;

        match timeout(SEND_TIMEOUT, waiting).await {
            Ok(Ok(result)) => result,
            Ok(Err(_)) => Err(stopped()),
            Err(failure) => {
                self.request_close();
                Err(io::Error::new(io::ErrorKind::TimedOut, failure))
            }
        }
    }

    /// 只请求关闭；run 返回才证明本循环和连接已结束。
    pub(crate) fn request_close(&self) {
        self.closing.send_replace(true);
    }
}

/// 独占 socket、IPC 窗口和本连接额度。
///
/// 调用方拥有 run 的任务及最终结果。
/// 本对象不启动隐藏任务，运行 future 销毁时释放所持资源。
///
/// @author lavyoung
/// @version 0.1.0
pub(crate) struct TerminalConnection {
    socket: TerminalWebSocket,
    events: Channel<TerminalPacket>,
    writes: mpsc::Receiver<WriteRequest>,
    receipts: mpsc::Receiver<Receipt>,
    closing: watch::Receiver<bool>,
    control: Option<(u64, Instant)>,
    output: Option<(u64, Instant)>,
    pending_controls: VecDeque<(String, Instant)>,
    next_delivery: u64,
    _permit: OwnedSemaphorePermit,
}

impl TerminalConnection {
    /// 许可由可信接入入口在握手前取得。
    ///
    /// 接管已建立连接，返回连接所有者及可克隆发送端。
    pub(crate) fn new(
        socket: TerminalWebSocket,
        events: Channel<TerminalPacket>,
        permit: OwnedSemaphorePermit,
    ) -> (Self, TerminalSender) {
        let (writes, write_rx) = mpsc::channel(1);
        let (receipts, receipt_rx) = mpsc::channel(2);
        let (closing, close_rx) = watch::channel(false);

        let sender = TerminalSender {
            writes,
            receipts,
            closing,
            write_slot: Arc::new(Semaphore::new(1)),
        };

        (
            Self {
                socket,
                events,
                writes: write_rx,
                receipts: receipt_rx,
                closing: close_rx,
                control: None,
                output: None,
                pending_controls: VecDeque::new(),
                next_delivery: 0,
                _permit: permit,
            },
            sender,
        )
    }

    /// 运行一个收发循环，保留原始失败供调用边界处理。
    pub(crate) async fn run(mut self) -> io::Result<()> {
        let outcome = self.transfer().await;

        let outcome = match outcome {
            Ok(peer_closed) => self.finish_close(peer_closed).await,
            Err(failure) => Err(failure),
        };

        // 错误路径不恢复可能部分完成的写入，释放整个数据连接。
        drop(self.socket);

        let notified = self.events.send(TerminalPacket::Closed {
            clean: outcome.is_ok(),
        });

        // 已有原始故障优先；结束通知尽力交付，不覆盖故障。
        outcome.and_then(|()| notified.map_err(io::Error::other))
    }

    async fn transfer(&mut self) -> io::Result<bool> {
        loop {
            if *self.closing.borrow() {
                return Ok(false);
            }

            self.deliver_control()?;

            let deadline = [self.control, self.output]
                .into_iter()
                .flatten()
                .map(|(_, deadline)| deadline)
                .min();

            if deadline.is_some_and(|until| Instant::now() >= until) {
                return Err(io::Error::new(
                    io::ErrorKind::TimedOut,
                    "IPC consumer did not confirm delivery",
                ));
            }

            tokio::select! {
                // 关闭和消费确认不排在正文提交后面。
                biased;

                _ = self.closing.changed() => return Ok(false),

                receipt = self.receipts.recv() => {
                    let Some(receipt) = receipt else {
                        return Ok(false);
                    };

                    let pending = match receipt.kind {
                        DeliveryKind::Control => &mut self.control,
                        DeliveryKind::Output => &mut self.output,
                    };

                    if !matches!(
                        pending,
                        Some((id, until))
                            if *id == receipt.id && Instant::now() < *until
                    ) {
                        let _ = receipt.completed.send(
                            Err(invalid_receipt())
                        );
                        return Err(invalid_receipt());
                    }

                    *pending = None;
                    let _ = receipt.completed.send(Ok(()));
                }

                request = self.writes.recv() => {
                    let Some(request) = request else {
                        return Ok(false);
                    };

                    if request.completed.is_closed() {
                        return Ok(false);
                    }

                    let result = tokio::select! {
                        biased;

                        _ = self.closing.changed() => {
                            let _ = request.completed.send(
                                Err(stopped())
                            );
                            return Err(stopped());
                        }

                        result = timeout_at(
                            request.deadline,
                            self.socket.send(request.message),
                        ) => {
                            match result {
                                Ok(result) => {
                                    result.map_err(io::Error::other)
                                }
                                Err(cause) => Err(io::Error::new(
                                    io::ErrorKind::TimedOut,
                                    cause,
                                )),
                            }
                        }
                    };

                    if let Err(failure) = result {
                        let shared = Arc::new(failure);
                        drop(request._permit);

                        let _ = request.completed.send(Err(
                            io::Error::other(shared.clone())
                        ));

                        return Err(io::Error::other(shared));
                    }

                    drop(request._permit);
                    let _ = request.completed.send(Ok(()));
                }

                message = self.socket.next() => {
                    let message = message
                        .ok_or_else(|| io::Error::new(
                            io::ErrorKind::UnexpectedEof,
                            "Terminal transport ended without close",
                        ))?
                        .map_err(io::Error::other)?;

                    match message {
                        Message::Text(text) => {
                            if text.is_empty()
                                || text.len() > MAX_CONTROL_BYTES
                                || self.pending_controls.len()
                                    >= MAX_PENDING_CONTROLS
                            {
                                return Err(io::Error::new(
                                    io::ErrorKind::InvalidData,
                                    "Terminal control limit exceeded",
                                ));
                            }

                            self.pending_controls.push_back((
                                text.to_string(),
                                Instant::now()
                                    + CONTROL_CONSUME_TIMEOUT,
                            ));
                        }

                        Message::Binary(bytes) => {
                            if !(13..=MAX_MESSAGE_BYTES)
                                .contains(&bytes.len())
                                || self.output.is_some()
                            {
                                return Err(io::Error::new(
                                    io::ErrorKind::InvalidData,
                                    "Terminal output limit exceeded",
                                ));
                            }

                            let id = self.next_id()?;

                            self.output = Some((
                                id,
                                Instant::now()
                                    + OUTPUT_CONSUME_TIMEOUT,
                            ));

                            self.events
                                .send(TerminalPacket::Output {
                                    delivery: id.to_string(),
                                    bytes: bytes.to_vec(),
                                })
                                .map_err(io::Error::other)?;
                        }

                        Message::Ping(bytes) => {
                            timeout(
                                SEND_TIMEOUT,
                                self.socket.send(Message::Pong(bytes)),
                            )
                            .await
                            .map_err(|cause| io::Error::new(
                                io::ErrorKind::TimedOut,
                                cause,
                            ))?
                            .map_err(io::Error::other)?;
                        }

                        Message::Pong(_) => {}

                        Message::Close(frame) => {
                            if frame.is_some_and(
                                |frame| frame.code != CloseCode::Normal
                            ) {
                                return Err(io::Error::new(
                                    io::ErrorKind::ConnectionAborted,
                                    "Peer terminated terminal",
                                ));
                            }

                            return Ok(true);
                        }

                        _ => return Err(io::Error::new(
                            io::ErrorKind::InvalidData,
                            "Unsupported terminal message",
                        )),
                    }
                }

                _ = async {
                    match deadline {
                        Some(until) => sleep_until(until).await,
                        None => std::future::pending::<()>().await,
                    }
                } => {
                    return Err(io::Error::new(
                        io::ErrorKind::TimedOut,
                        "IPC consumer did not confirm delivery",
                    ));
                }
            }
        }
    }

    fn next_id(&mut self) -> io::Result<u64> {
        self.next_delivery = self
            .next_delivery
            .checked_add(1)
            .ok_or_else(|| io::Error::other("IPC delivery counter exhausted"))?;

        Ok(self.next_delivery)
    }

    fn deliver_control(&mut self) -> io::Result<()> {
        if self.control.is_none() {
            if let Some((text, until)) = self.pending_controls.pop_front() {
                if Instant::now() >= until {
                    return Err(io::Error::new(
                        io::ErrorKind::TimedOut,
                        "IPC control delivery expired",
                    ));
                }

                let id = self.next_id()?;
                self.control = Some((id, until));

                self.events
                    .send(TerminalPacket::Control {
                        delivery: id.to_string(),
                        text,
                    })
                    .map_err(io::Error::other)?;
            }
        }

        Ok(())
    }

    async fn finish_close(&mut self, peer_closed: bool) -> io::Result<()> {
        let deadline = Instant::now() + CLOSE_TIMEOUT;

        timeout_at(deadline, async {
            if peer_closed {
                return self.socket.flush().await.map_err(io::Error::other);
            }

            self.socket.close(None).await.map_err(io::Error::other)?;

            loop {
                match self.socket.next().await {
                    None | Some(Ok(Message::Close(_))) => {
                        return Ok(());
                    }
                    Some(Ok(_)) => {}
                    Some(Err(failure)) => {
                        return Err(io::Error::other(failure));
                    }
                }
            }
        })
            .await
            .map_err(|cause| io::Error::new(io::ErrorKind::TimedOut, cause))?
    }
}

fn busy() -> io::Error {
    io::Error::new(io::ErrorKind::WouldBlock, "Terminal transport is busy")
}

fn stopped() -> io::Error {
    io::Error::new(
        io::ErrorKind::NotConnected,
        "Terminal transport is stopping",
    )
}

fn invalid_receipt() -> io::Error {
    io::Error::new(
        io::ErrorKind::InvalidData,
        "IPC receipt does not match delivery",
    )
}

fn rejected<T>(failure: mpsc::error::TrySendError<T>) -> io::Error {
    match failure {
        mpsc::error::TrySendError::Full(_) => busy(),
        mpsc::error::TrySendError::Closed(_) => stopped(),
    }
}
