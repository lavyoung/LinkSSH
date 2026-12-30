#![cfg(feature = "bundled-backend")]

#[path = "../src/local_api_protocol.rs"]
#[allow(dead_code)]
mod local_api_protocol;

// 直接编译原生内部模块，保持生产类型不对外公开。
mod local_api_session {
    include!("../src/local_api_session.rs");

    // 仅测试模块访问私有字段，生产类型不增加注入秘密的构造入口。
    pub(super) fn synthetic_token(bytes: [u8; 32]) -> LocalApiSessionToken {
        LocalApiSessionToken {
            token: Zeroizing::new(bytes),
            startup_attempted: false,
        }
    }
}

use local_api_session::LocalApiSessionToken;
use std::io::{self, Write};
use std::sync::Arc;
use zeroize::{Zeroize, Zeroizing};

#[test]
fn formats_fixed_length_lowercase_hex_with_leading_zeroes() {
    let mut bytes = [0u8; 32];
    bytes[..4].copy_from_slice(&[0x00, 0x01, 0xab, 0xff]);
    let token = local_api_session::synthetic_token(bytes);
    bytes.zeroize();
    let header = token.authorization_header();
    assert_eq!(header.len(), 71);
    assert!(header.starts_with("Bearer 0001abff"));
    assert!(header[15..].bytes().all(|value| value == b'0'));
    assert!(
        header[7..]
            .bytes()
            .all(|value| value.is_ascii_digit() || (b'a'..=b'f').contains(&value))
    );
}

#[test]
fn header_and_startup_frame_encode_the_same_token() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    let before = token.authorization_header();
    let mut writer = RecordingWriter::new(usize::MAX);
    token.send_startup_frame(&mut writer).unwrap();
    let after = token.authorization_header();
    assert!(
        before.as_bytes() == after.as_bytes(),
        "formatting must not change the token"
    );
    let mut decoded = Zeroizing::new(Vec::with_capacity(32));
    for pair in after.as_bytes()[7..].chunks_exact(2) {
        let text = std::str::from_utf8(pair).unwrap();
        decoded.push(u8::from_str_radix(text, 16).unwrap());
    }
    assert!(
        decoded.as_slice() == &writer.bytes[5..],
        "header must identify the startup session"
    );
}

#[test]
fn clearing_header_buffer_does_not_modify_original_token() {
    let token = local_api_session::synthetic_token([0x35; 32]);
    let mut header = token.authorization_header();
    header.zeroize();
    assert!(header.is_empty());
    let another = token.authorization_header();
    assert_eq!(another.len(), 71);
    assert!(
        another[7..]
            .as_bytes()
            .chunks_exact(2)
            .all(|pair| pair == b"35")
    );
}

#[test]
fn writes_exactly_one_java_compatible_frame_and_flushes() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    let mut writer = RecordingWriter::new(usize::MAX);
    token
        .send_startup_frame(&mut writer)
        .expect("startup frame");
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
    token
        .send_startup_frame(&mut writer)
        .expect("interrupted write");
    assert_eq!(writer.bytes.len(), 37);
    assert!(writer.bytes.starts_with(b"LSAS\x01"));
    assert_eq!(writer.flushes, 1);
}

#[test]
fn refuses_second_attempt_after_success_without_touching_another_channel() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    token
        .send_startup_frame(&mut RecordingWriter::new(usize::MAX))
        .expect("first frame");
    assert_eq!(
        token
            .send_startup_frame(&mut UntouchedWriter)
            .unwrap_err()
            .kind(),
        io::ErrorKind::InvalidInput
    );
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
        assert_eq!(
            token
                .send_startup_frame(&mut UntouchedWriter)
                .unwrap_err()
                .kind(),
            io::ErrorKind::InvalidInput
        );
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
    assert_eq!(
        token
            .send_startup_frame(&mut UntouchedWriter)
            .unwrap_err()
            .kind(),
        io::ErrorKind::InvalidInput
    );
}

#[test]
fn rejects_zero_progress_and_does_not_retry_whole_frame() {
    let mut token = LocalApiSessionToken::generate().expect("test random source");
    let mut writer = RecordingWriter::new(0);
    assert_eq!(
        token.send_startup_frame(&mut writer).unwrap_err().kind(),
        io::ErrorKind::WriteZero
    );
    assert_eq!(writer.writes, 1);
    assert_eq!(writer.flushes, 0);
    assert_eq!(
        token
            .send_startup_frame(&mut UntouchedWriter)
            .unwrap_err()
            .kind(),
        io::ErrorKind::InvalidInput
    );
}

fn assert_original_failure(failure: &io::Error, expected: &Arc<()>) {
    let original = failure
        .get_ref()
        .and_then(|error| error.downcast_ref::<SyntheticFailure>())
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
                return Err(io::Error::new(
                    io::ErrorKind::BrokenPipe,
                    SyntheticFailure(Arc::clone(marker)),
                ));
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
