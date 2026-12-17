#![cfg(feature = "bundled-backend")]

// 直接编译原生内部模块，保持生产类型不对外公开。
#[path = "../src/local_api_session.rs"]
mod local_api_session;

use local_api_session::LocalApiSessionToken;
use std::io::{self, Write};
use std::sync::Arc;
use zeroize::Zeroizing;

#[test]
fn writes_exactly_one_java_compatible_frame_and_flushes() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    let mut writer = RecordingWriter::new(usize::MAX);
    token.send_startup_frame(&mut writer).expect("startup frame");
    assert_eq!(writer.bytes.len(), 37);
    assert!(writer.bytes.starts_with(b"LSAS\x01"));
    assert_eq!(writer.flushes, 1);
}

#[test]
fn completes_short_writes_without_repeating_header() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    let mut writer = RecordingWriter::new(2);
    token.send_startup_frame(&mut writer).expect("short writes");
    assert_eq!(writer.bytes.len(), 37);
    assert!(writer.bytes.starts_with(b"LSAS\x01"));
    assert!(writer.writes > 3);
    assert_eq!(writer.flushes, 1);
}

#[test]
fn retries_an_interrupted_write_within_the_same_attempt() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    let mut writer = RecordingWriter::new(usize::MAX);
    writer.interrupt_once = true;
    token.send_startup_frame(&mut writer).expect("interrupted write");
    assert_eq!(writer.bytes.len(), 37);
    assert!(writer.bytes.starts_with(b"LSAS\x01"));
    assert_eq!(writer.flushes, 1);
}

#[test]
fn refuses_second_attempt_after_success_without_touching_another_channel() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    token.send_startup_frame(&mut RecordingWriter::new(usize::MAX)).expect("first frame");
    assert_eq!(token.send_startup_frame(&mut UntouchedWriter).unwrap_err().kind(), io::ErrorKind::InvalidInput);
}

#[test]
fn preserves_original_failure_and_refuses_retry_after_any_partial_frame() {
    for limit in [0, 4, 5, 7, 36] {
        let mut token = LocalApiSessionToken::generate().expect("test random source");
        let marker = Arc::new(());
        let mut writer = RecordingWriter::new(usize::MAX);
        writer.fail_at = Some((limit, Arc::clone(&marker)));
        let failure = token.send_startup_frame(&mut writer).unwrap_err();
        assert_eq!(failure.kind(), io::ErrorKind::BrokenPipe);
        assert_original_failure(&failure, &marker);
        assert_eq!(writer.bytes.len(), limit);
        assert_eq!(writer.flushes, 0);
        assert_eq!(token.send_startup_frame(&mut UntouchedWriter).unwrap_err().kind(), io::ErrorKind::InvalidInput);
    }
}

#[test]
fn preserves_flush_failure_and_refuses_replay_of_completed_frame() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    let marker = Arc::new(());
    let mut writer = RecordingWriter::new(usize::MAX);
    writer.flush_failure = Some(Arc::clone(&marker));
    let failure = token.send_startup_frame(&mut writer).unwrap_err();
    assert_original_failure(&failure, &marker);
    assert_eq!(writer.bytes.len(), 37);
    assert_eq!(writer.flushes, 1);
    assert_eq!(token.send_startup_frame(&mut UntouchedWriter).unwrap_err().kind(), io::ErrorKind::InvalidInput);
}

#[test]
fn rejects_zero_progress_and_does_not_retry_whole_frame() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    let mut writer = RecordingWriter::new(0);
    assert_eq!(token.send_startup_frame(&mut writer).unwrap_err().kind(), io::ErrorKind::WriteZero);
    assert_eq!(writer.writes, 1);
    assert_eq!(writer.flushes, 0);
    assert_eq!(token.send_startup_frame(&mut UntouchedWriter).unwrap_err().kind(), io::ErrorKind::InvalidInput);
}

fn assert_original_failure(failure: &io::Error, expected: &Arc<()>) {
    let original = failure.get_ref().and_then(|error| error.downcast_ref::<SyntheticFailure>())
        .expect("original diagnostic is retained");
    assert!(Arc::ptr_eq(&original.0, expected));
}

#[derive(Debug)]
struct SyntheticFailure(Arc<()>);

impl std::fmt::Display for SyntheticFailure {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("synthetic channel failure")
    }
}

impl std::error::Error for SyntheticFailure {}

struct RecordingWriter {
    // 只保存测试生成的随机材料；不在断言中输出正文，退出时清理。
    bytes: Zeroizing<Vec<u8>>,
    max_write: usize,
    writes: usize,
    flushes: usize,
    interrupt_once: bool,
    fail_at: Option<(usize, Arc<()>)>,
    flush_failure: Option<Arc<()>>,
}

impl RecordingWriter {
    fn new(max_write: usize) -> Self {
        Self {
            bytes: Zeroizing::new(Vec::with_capacity(37)),
            max_write,
            writes: 0,
            flushes: 0,
            interrupt_once: false,
            fail_at: None,
            flush_failure: None,
        }
    }
}

impl Write for RecordingWriter {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        self.writes += 1;
        if self.interrupt_once {
            self.interrupt_once = false;
            return Err(io::Error::from(io::ErrorKind::Interrupted));
        }
        let mut count = bytes.len().min(self.max_write);
        if let Some((limit, marker)) = &self.fail_at {
            if self.bytes.len() == *limit {
                return Err(io::Error::new(io::ErrorKind::BrokenPipe, SyntheticFailure(Arc::clone(marker))));
            }
            count = count.min(limit - self.bytes.len());
        }
        self.bytes.extend_from_slice(&bytes[..count]);
        Ok(count)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.flushes += 1;
        match &self.flush_failure {
            Some(marker) => Err(io::Error::other(SyntheticFailure(Arc::clone(marker)))),
            None => Ok(()),
        }
    }
}

struct UntouchedWriter;

impl Write for UntouchedWriter {
    fn write(&mut self, _bytes: &[u8]) -> io::Result<usize> {
        panic!("a second attempt must not access a channel");
    }

    fn flush(&mut self) -> io::Result<()> {
        panic!("a second attempt must not flush a channel");
    }
}
