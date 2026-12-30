fn main() {
    println!("cargo:rerun-if-env-changed=LINKSSH_PACKAGE_VARIANT");
    println!("cargo:rerun-if-env-changed=TAURI_CONFIG");

    match std::env::var("LINKSSH_PACKAGE_VARIANT") {
        Ok(variant) => verify_distribution(&variant),
        Err(_) if std::env::var("PROFILE").as_deref() == Ok("release") => {
            panic!("Release builds require npm run package:bundled or npm run package:client");
        }
        Err(_) => {}
    }

    // Tauri 默认仅为应用嵌入清单，lib 测试同样需要 Common Controls v6。
    // 与官方示例一致，MSVC 下由链接器统一嵌入，避免两套资源重复定义。
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows")
        && std::env::var("CARGO_CFG_TARGET_ENV").as_deref() == Ok("msvc")
    {
        let manifest = std::path::PathBuf::from(
            std::env::var_os("CARGO_MANIFEST_DIR").expect("Cargo manifest directory missing"),
        ).join("windows-app-manifest.xml");
        println!("cargo:rerun-if-changed={}", manifest.display());
        println!("cargo:rustc-link-arg=/MANIFEST:EMBED");
        println!("cargo:rustc-link-arg=/MANIFESTINPUT:{}", manifest.display());
        let attributes = tauri_build::Attributes::new()
            .windows_attributes(tauri_build::WindowsAttributes::new_without_app_manifest());
        tauri_build::try_build(attributes).expect("Failed to build Tauri application resources");
    } else {
        tauri_build::build();
    }
}

/// 构建期校验制品类型，避免编译 feature 和 Tauri 资源覆盖配置交叉使用。
fn verify_distribution(variant: &str) {
    let bundled = std::env::var_os("CARGO_FEATURE_BUNDLED_BACKEND").is_some();
    assert!(
        matches!(variant, "bundled" | "client"),
        "Unknown desktop distribution"
    );
    assert_eq!(
        bundled,
        variant == "bundled",
        "Distribution and Cargo features disagree"
    );

    let raw = std::env::var("TAURI_CONFIG")
        .expect("Distribution builds require the selected Tauri override");
    let config: serde_json::Value =
        serde_json::from_str(&raw).expect("Invalid Tauri override JSON");
    let resources = &config["bundle"]["resources"];
    let expected_id = if bundled {
        "com.lavyoung.ai.linkssh"
    } else {
        "com.lavyoung.ai.linkssh.client"
    };
    assert_eq!(
        config["identifier"].as_str(),
        Some(expected_id),
        "Distribution installer identifier disagrees"
    );
    assert_eq!(
        config["bundle"]["externalBin"],
        serde_json::json!([]),
        "Undeclared external binaries are forbidden"
    );

    if bundled {
        assert_eq!(
            resources,
            &serde_json::json!({
                "bundle-input/backend/linkssh-backend.jar": "backend/linkssh-backend.jar",
                "bundle-input/runtime/": "runtime/"
            }),
            "Bundled resources must contain the declared backend and runtime only"
        );
    } else {
        assert_eq!(
            resources,
            &serde_json::json!([]),
            "Client distribution must not contain backend resources"
        );
    }
}
