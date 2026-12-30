#![cfg(not(feature = "bundled-backend"))]

#[path = "../src/remote_backend_configuration.rs"]
mod remote_backend_configuration;

use remote_backend_configuration::RemoteBackendConfiguration;
use std::fs;
use std::io;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

#[test]
fn preserves_server_origin_and_reverse_proxy_prefix() {
    let fixture = Fixture::new();
    for address in [
        "https://ssh.example.invalid/linkssh",
        "https://ssh.example.invalid:8443/team/linkssh/",
        "http://127.0.0.1:8081",
        "https://[2001:db8::1]:8443/prefix",
        "https://ssh.example.invalid/a%20b",
    ] {
        fixture.write(&serde_json::to_vec(&serde_json::json!({"baseUrl": address})).unwrap());
        let configuration = RemoteBackendConfiguration::load(&fixture.file).unwrap();
        assert_eq!(
            configuration.base_url(),
            &tauri::Url::parse(address).unwrap()
        );
    }
}

#[test]
fn trims_outer_whitespace_without_losing_path() {
    let fixture = Fixture::new();
    fixture.write(br#"{"baseUrl":"  https://ssh.example.invalid/prefix/  "}"#);
    assert_eq!(
        RemoteBackendConfiguration::load(&fixture.file)
            .unwrap()
            .base_url()
            .as_str(),
        "https://ssh.example.invalid/prefix/"
    );
}

#[test]
fn preserves_missing_file_failure_without_creating_a_default() {
    let fixture = Fixture::new();
    assert_eq!(failure(&fixture).kind(), io::ErrorKind::NotFound);
    assert!(!fixture.file.exists());
}

#[test]
fn rejects_empty_malformed_missing_unknown_duplicate_and_wrong_typed_fields() {
    let fixture = Fixture::new();
    for document in [
        "",
        "{",
        "{}",
        "[]",
        "null",
        r#"{"baseURL":"https://ssh.example.invalid"}"#,
        r#"{"baseUrl":42}"#,
        r#"{"baseUrl":null}"#,
        r#"{"baseUrl":"https://ssh.example.invalid","mode":"local"}"#,
        r#"{"baseUrl":"https://ssh.example.invalid","baseUrl":"https://other.example.invalid"}"#,
    ] {
        fixture.write(document.as_bytes());
        let error = failure(&fixture);
        assert_eq!(error.kind(), io::ErrorKind::InvalidData);
        assert!(
            error
                .get_ref()
                .and_then(|cause| cause.downcast_ref::<serde_json::Error>())
                .is_some()
        );
    }
}

#[test]
fn accepts_exact_size_limit_but_rejects_one_byte_more() {
    let fixture = Fixture::new();
    let mut document = br#"{"baseUrl":"https://ssh.example.invalid"}"#.to_vec();
    document.resize(8192, b' ');
    fixture.write(&document);
    assert!(RemoteBackendConfiguration::load(&fixture.file).is_ok());
    document.push(b' ');
    fixture.write(&document);
    let error = failure(&fixture);
    assert_eq!(error.kind(), io::ErrorKind::InvalidData);
    assert!(error.to_string().contains("size limit"));
}

#[test]
fn rejects_unsupported_schemes_relative_addresses_and_missing_host() {
    let fixture = Fixture::new();
    for address in [
        "",
        "/api",
        "ssh.example.invalid",
        "file:///tmp/config",
        "ftp://ssh.example.invalid",
        "ws://ssh.example.invalid",
        "javascript:void(0)",
        "https://",
        "https://[broken",
    ] {
        fixture.write(&serde_json::to_vec(&serde_json::json!({"baseUrl": address})).unwrap());
        assert_eq!(failure(&fixture).kind(), io::ErrorKind::InvalidData);
    }
}

#[test]
fn rejects_user_information_queries_and_fragments_without_echoing_input() {
    let fixture = Fixture::new();
    for address in [
        "https://synthetic-user@ssh.example.invalid",
        "https://user:synthetic-marker@ssh.example.invalid",
        "https://ssh.example.invalid?value=synthetic-marker",
        "https://ssh.example.invalid#synthetic-marker",
        "https://ssh.example.invalid?",
        "https://ssh.example.invalid#",
    ] {
        fixture.write(&serde_json::to_vec(&serde_json::json!({"baseUrl": address})).unwrap());
        let error = failure(&fixture);
        assert_eq!(error.kind(), io::ErrorKind::InvalidData);
        assert!(!error.to_string().contains("synthetic-marker"));
        assert!(!error.to_string().contains("synthetic-user"));
    }
}

fn failure(fixture: &Fixture) -> io::Error {
    match RemoteBackendConfiguration::load(&fixture.file) {
        Ok(_) => panic!("invalid configuration must fail"),
        Err(error) => error,
    }
}

struct Fixture {
    parent: PathBuf,
    directory: PathBuf,
    file: PathBuf,
}

impl Fixture {
    fn new() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let parent = fs::canonicalize(std::env::temp_dir()).unwrap();
        let timestamp = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let directory = parent.join(format!(
            "linkssh-remote-config-test-{}-{}-{}",
            std::process::id(),
            timestamp,
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir(&directory).unwrap();
        Self {
            file: directory.join("connection.json"),
            directory,
            parent,
        }
    }

    fn write(&self, contents: &[u8]) {
        fs::write(&self.file, contents).unwrap();
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        if self.directory.parent() == Some(self.parent.as_path())
            && self.directory.file_name().is_some_and(|name| {
            name.to_string_lossy()
                .starts_with("linkssh-remote-config-test-")
        })
        {
            if let Err(error) = fs::remove_dir_all(&self.directory) {
                eprintln!("Configuration fixture cleanup failed: {error}");
            }
        }
    }
}
