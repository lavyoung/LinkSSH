use crate::local_api_protocol::{
    FRAME_HEADER_LENGTH, MAGIC_LENGTH, READY_FRAME_LENGTH, READY_MAGIC, READY_VERSION,
};
use std::io::{self, Read};
use std::net::{Ipv4Addr, SocketAddrV4};
use std::process::ChildStdout;
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

/// 启动等待允许的最大剩余预算。
const MAX_STARTUP_WAIT: Duration = Duration::from_secs(30);

/// 在启动截止时间内读取当前子进程报告的地址。
///
/// output 必须来自本次创建的 Java 子进程。
/// deadline 由进程所有者从启动开始计算，各阶段共享同一截止时间。
///
/// 本函数只负责读取，不管理子进程。
/// 读取失败后，调用方必须回收所属子进程，使管道关闭。
/// 超时不会强制取消底层阻塞读取。
///
/// # Errors
///
/// 截止时间已过或等待超时返回 TimedOut；
/// 剩余预算超过三十秒返回 InvalidInput；
/// 无效帧返回 InvalidData；底层读取错误保留并传播。
pub(crate) fn receive_ready_address(
    mut output: ChildStdout,
    deadline: Instant,
) -> io::Result<SocketAddrV4> {
    let remaining = deadline.saturating_duration_since(Instant::now());

    if remaining.is_zero() {
        return Err(readiness_timeout());
    }

    if remaining > MAX_STARTUP_WAIT {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Local backend startup budget exceeds thirty seconds",
        ));
    }

    let (sender, receiver) = mpsc::sync_channel(1);

    let _reader = thread::Builder::new()
        .name("linkssh-backend-ready-reader".to_owned())
        .spawn(move || {
            let result = read_ready_address(&mut output);

            // 等待方可能已超时，不再接收结果。
            let _ = sender.send(result);
        })?;

    let remaining = deadline.saturating_duration_since(Instant::now());

    let result = receiver.recv_timeout(remaining).map_err(|cause| {
        let kind = match cause {
            mpsc::RecvTimeoutError::Timeout => io::ErrorKind::TimedOut,
            mpsc::RecvTimeoutError::Disconnected => io::ErrorKind::BrokenPipe,
        };

        io::Error::new(kind, cause)
    })?;

    let address = result?;

    // 拒绝已超过截止时间才交付的成功结果。
    if Instant::now() >= deadline {
        return Err(readiness_timeout());
    }

    Ok(address)
}

/// 读取并校验一帧，不等待输出流结束。
///
/// 返回地址只使用固定环回 IP 和帧中的非零端口。
/// 不接受输出中的主机名、URL 或其他目标地址。
fn read_ready_address(output: &mut impl Read) -> io::Result<SocketAddrV4> {
    let mut frame = [0u8; READY_FRAME_LENGTH];
    output.read_exact(&mut frame)?;

    if &frame[..MAGIC_LENGTH] != READY_MAGIC {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "Invalid local backend ready frame",
        ));
    }

    if frame[MAGIC_LENGTH] != READY_VERSION {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "Unsupported local backend ready version",
        ));
    }

    let port = u16::from_be_bytes([frame[FRAME_HEADER_LENGTH], frame[FRAME_HEADER_LENGTH + 1]]);

    if port == 0 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "Local backend ready port must not be zero",
        ));
    }

    Ok(SocketAddrV4::new(Ipv4Addr::LOCALHOST, port))
}

/// 创建固定、安全的启动超时错误。
fn readiness_timeout() -> io::Error {
    io::Error::new(
        io::ErrorKind::TimedOut,
        "Local backend readiness deadline expired",
    )
}
