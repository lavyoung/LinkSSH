#![cfg(feature = "bundled-backend")]

#[path = "../src/local_api_protocol.rs"]
mod local_api_protocol;

mod local_api_session {
    include!("../src/local_api_session.rs");

    pub(super) fn synthetic_token(bytes: [u8; 32]) -> LocalApiSessionToken {
        LocalApiSessionToken {
            token: Zeroizing::new(bytes),
            startup_attempted: false,
        }
    }
}

mod local_backend_ready {
    #![allow(dead_code)]
    include!("../src/local_backend_ready.rs");

    pub(super) fn parse(bytes: &[u8]) -> io::Result<std::net::SocketAddrV4> {
        read_ready_address(&mut std::io::Cursor::new(bytes))
    }
}

fn vectors() -> serde_json::Value {
    serde_json::from_str(include_str!(
        "../../../docs/contracts/local-api-protocol-v1.json"
    ))
        .expect("shared synthetic protocol vectors")
}

fn hex(value: &str) -> Vec<u8> {
    value
        .as_bytes()
        .chunks_exact(2)
        .map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap())
        .collect()
}

#[test]
fn writes_shared_startup_vector_and_matching_authorization() {
    let vector = vectors();
    let bytes: [u8; 32] = hex(vector["tokenHex"].as_str().unwrap())
        .try_into()
        .unwrap();
    let mut token = local_api_session::synthetic_token(bytes);
    let mut frame = Vec::new();

    token.send_startup_frame(&mut frame).unwrap();

    assert_eq!(frame, hex(vector["startupHex"].as_str().unwrap()));
    assert_eq!(
        token.authorization_header().as_str(),
        vector["authorization"].as_str().unwrap()
    );
}

#[test]
fn parses_shared_ready_vectors_with_actual_decoder() {
    for vector in vectors()["ready"].as_array().unwrap() {
        let frame = hex(vector["frameHex"].as_str().unwrap());
        let address = local_backend_ready::parse(&frame).unwrap();
        assert_eq!(address.ip(), &std::net::Ipv4Addr::LOCALHOST);
        assert_eq!(u64::from(address.port()), vector["port"].as_u64().unwrap());
    }
}

#[test]
fn sends_the_shared_shutdown_frame_used_by_process_owner() {
    use std::io::Write;
    let mut output = Vec::new();
    output
        .write_all(&local_api_protocol::SHUTDOWN_FRAME)
        .unwrap();
    assert_eq!(output, hex(vectors()["shutdownHex"].as_str().unwrap()));
}
