#[path = "../src/backend_endpoint.rs"]
mod backend_endpoint;
#[cfg(not(feature = "bundled-backend"))]
#[path = "../src/remote_backend_configuration.rs"]
mod remote_backend_configuration;

use backend_endpoint::BackendEndpoint;

#[cfg(feature = "bundled-backend")]
mod bundled {
    use super::*;
    use std::io;
    use std::net::{Ipv4Addr, SocketAddrV4};

    #[test]
    fn serializes_only_the_current_loopback_base_url() {
        for port in [1, 8081, 49152, 65535] {
            let endpoint =
                BackendEndpoint::from_local(SocketAddrV4::new(Ipv4Addr::LOCALHOST, port)).unwrap();
            let expected = serde_json::json!({"baseUrl": format!("http://127.0.0.1:{port}")});
            assert_eq!(serde_json::to_value(&endpoint).unwrap(), expected);
            assert_eq!(serde_json::to_value(endpoint.clone()).unwrap(), expected);
        }
    }

    #[test]
    fn rejects_non_loopback_or_zero_port() {
        for address in [
            "0.0.0.0:8081",
            "192.0.2.1:8081",
            "127.0.0.2:8081",
            "127.0.0.1:0",
        ] {
            match BackendEndpoint::from_local(address.parse().unwrap()) {
                Ok(_) => panic!("invalid bundled endpoint must fail"),
                Err(error) => assert_eq!(error.kind(), io::ErrorKind::InvalidInput),
            }
        }
    }
}

#[cfg(not(feature = "bundled-backend"))]
mod client {
    use super::*;
    use std::fs;
    use std::io;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::time::{SystemTime, UNIX_EPOCH};

    #[test]
    fn serializes_only_remote_url_including_reverse_proxy_prefix() {
        let fixture = Fixture::new();
        fs::write(
            &fixture.file,
            br#"{"baseUrl":"https://ssh.example.invalid:8443/team/linkssh/"}"#,
        )
            .unwrap();
        let endpoint = BackendEndpoint::load_remote(&fixture.file).unwrap();
        let expected =
            serde_json::json!({"baseUrl":"https://ssh.example.invalid:8443/team/linkssh/"});
        assert_eq!(serde_json::to_value(&endpoint).unwrap(), expected);
        assert_eq!(serde_json::to_value(endpoint.clone()).unwrap(), expected);
    }

    #[test]
    fn propagates_missing_configuration_without_local_fallback() {
        let fixture = Fixture::new();
        match BackendEndpoint::load_remote(&fixture.file) {
            Ok(_) => panic!("missing remote configuration must fail"),
            Err(error) => assert_eq!(error.kind(), io::ErrorKind::NotFound),
        }
        assert!(!fixture.file.exists());
    }

    #[test]
    fn preserves_configuration_validation_failure() {
        let fixture = Fixture::new();
        fs::write(
            &fixture.file,
            br#"{"baseUrl":"https://ssh.example.invalid","mode":"local"}"#,
        )
            .unwrap();
        match BackendEndpoint::load_remote(&fixture.file) {
            Ok(_) => panic!("invalid remote configuration must fail"),
            Err(error) => {
                assert_eq!(error.kind(), io::ErrorKind::InvalidData);
                assert!(
                    error
                        .get_ref()
                        .and_then(|cause| cause.downcast_ref::<serde_json::Error>())
                        .is_some()
                );
            }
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
                "linkssh-endpoint-test-{}-{}-{}",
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
    }

    impl Drop for Fixture {
        fn drop(&mut self) {
            if self.directory.parent() == Some(self.parent.as_path())
                && self.directory.file_name().is_some_and(|name| {
                name.to_string_lossy().starts_with("linkssh-endpoint-test-")
            })
            {
                if let Err(error) = fs::remove_dir_all(&self.directory) {
                    eprintln!("Endpoint fixture cleanup failed: {error}");
                }
            }
        }
    }
}
