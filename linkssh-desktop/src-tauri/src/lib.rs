mod backend_endpoint;

#[cfg(feature = "bundled-backend")]
mod local_api_session;
#[cfg(feature = "bundled-backend")]
mod local_backend_process;
#[cfg(feature = "bundled-backend")]
mod local_backend_ready;

#[cfg(not(feature = "bundled-backend"))]
mod remote_backend_configuration;

#[cfg(not(feature = "bundled-backend"))]
use backend_endpoint::BackendEndpoint;
#[cfg(not(feature = "bundled-backend"))]
use tauri::Manager;

/// 返回启动时已经验证的后端地址快照。
///
/// 只提供非敏感地址，不接收前端提交的路径或 URL。
/// 当前先在纯客户端制品注册。
#[cfg(not(feature = "bundled-backend"))]
#[tauri::command]
fn get_backend_endpoint(
    endpoint: tauri::State<'_, BackendEndpoint>,
) -> BackendEndpoint {
    endpoint.inner().clone()
}

#[tauri::command]
fn greet(name: &str) -> String {
    format!("Hello, {}! You've been greeted from Rust!", name)
}

/// 按构建确定的交付类型启动桌面应用。
#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let builder = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init());

    #[cfg(not(feature = "bundled-backend"))]
    let builder = builder
        .setup(|app| {
            let configuration_path = app
                .path()
                .app_config_dir()?
                .join("connection.json");

            let endpoint =
                BackendEndpoint::load_remote(&configuration_path)?;

            if !app.manage(endpoint) {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::AlreadyExists,
                    "Backend endpoint state is already initialized",
                )
                    .into());
            }

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            greet,
            get_backend_endpoint
        ]);

    #[cfg(feature = "bundled-backend")]
    let builder = builder
        .invoke_handler(tauri::generate_handler![greet]);

    builder
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}
