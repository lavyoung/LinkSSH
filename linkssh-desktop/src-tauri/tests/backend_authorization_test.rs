#[path = "../src/backend_authorization.rs"]
mod backend_authorization;

use backend_authorization::BackendAuthorization;

#[cfg(not(feature = "bundled-backend"))]
#[test]
fn client_serializes_null_without_local_authentication_material() {
    assert_eq!(
        serde_json::to_value(BackendAuthorization::none()).unwrap(),
        serde_json::Value::Null
    );
}

#[cfg(feature = "bundled-backend")]
#[test]
fn bundled_serializes_the_owned_buffer_without_an_extra_response_object() {
    let authorization = BackendAuthorization::local(zeroize::Zeroizing::new(
        "synthetic-authorization".to_owned(),
    ));
    let mut encoded = zeroize::Zeroizing::new(Vec::new());
    serde_json::to_writer(&mut *encoded, &authorization).unwrap();
    assert!(encoded.as_slice() == br#""synthetic-authorization""#);
}

#[cfg(feature = "bundled-backend")]
#[test]
fn serialization_failure_is_propagated_without_fallback_to_null() {
    struct FailingWriter;
    impl std::io::Write for FailingWriter {
        fn write(&mut self, _bytes: &[u8]) -> std::io::Result<usize> {
            Err(std::io::Error::new(
                std::io::ErrorKind::BrokenPipe,
                "synthetic writer failure",
            ))
        }
        fn flush(&mut self) -> std::io::Result<()> {
            Ok(())
        }
    }
    let authorization = BackendAuthorization::local(zeroize::Zeroizing::new(
        "synthetic-authorization".to_owned(),
    ));
    let error = serde_json::to_writer(FailingWriter, &authorization).unwrap_err();
    assert!(error.is_io());
    assert!(!error.to_string().contains("synthetic-authorization"));
}
