mod backend_authorization;
mod backend_endpoint;

#[cfg(feature = "bundled-backend")]
mod local_api_protocol;
#[cfg(feature = "bundled-backend")]
mod local_api_session;
#[cfg(feature = "bundled-backend")]
mod local_backend_process;
#[cfg(feature = "bundled-backend")]
mod local_backend_ready;

#[cfg(not(feature = "bundled-backend"))]
mod remote_backend_configuration;

use backend_authorization::BackendAuthorization;
use backend_endpoint::BackendEndpoint;
use tauri::Manager;

#[cfg(feature = "bundled-backend")]
use local_backend_process::LocalBackendProcess;
#[cfg(feature = "bundled-backend")]
use std::sync::Mutex;

/// 返回启动时验证过的非敏感后端地址。
#[tauri::command]
fn get_backend_endpoint(endpoint: tauri::State<'_, BackendEndpoint>) -> BackendEndpoint {
    endpoint.inner().clone()
}

/// 为主窗口提供当前本地实例的临时认证值。
///
/// 不接受前端指定的 URL、路径或令牌。
/// 故障返回固定错误，不降级为无认证请求。
#[cfg(feature = "bundled-backend")]
#[tauri::command]
fn get_backend_authorization(
    window: tauri::WebviewWindow,
    state: tauri::State<'_, Mutex<Option<LocalBackendProcess>>>,
) -> Result<BackendAuthorization, String> {
    require_main_window(&window)?;

    let mut slot = state.lock().map_err(|_| {
        eprintln!("Local backend authorization state lock is poisoned");
        "LOCAL_API.AUTHORIZATION_UNAVAILABLE".to_owned()
    })?;

    let backend = slot.as_mut().ok_or_else(|| {
        eprintln!("Local backend authorization state is unavailable");
        "LOCAL_API.AUTHORIZATION_UNAVAILABLE".to_owned()
    })?;

    let header = backend.authorization_header().map_err(|error| {
        eprintln!("Local backend authorization access failed: {error}");
        "LOCAL_API.AUTHORIZATION_UNAVAILABLE".to_owned()
    })?;

    Ok(BackendAuthorization::local(header))
}

/// 纯客户端不使用本地后端启动令牌。
///
/// 外部服务的身份认证另行接入。
#[cfg(not(feature = "bundled-backend"))]
#[tauri::command]
fn get_backend_authorization(window: tauri::WebviewWindow) -> Result<BackendAuthorization, String> {
    require_main_window(&window)?;
    Ok(BackendAuthorization::none())
}

/// 将认证查询限定到应用主窗口。
///
/// 窗口身份由 Tauri 注入，不读取前端自报的标签。
fn require_main_window(window: &tauri::WebviewWindow) -> Result<(), String> {
    if window.label() != "main" {
        return Err("LOCAL_API.REQUEST_REJECTED".to_owned());
    }

    Ok(())
}

#[tauri::command]
fn greet(name: &str) -> String {
    format!("Hello, {}! You've been greeted from Rust!", name)
}

/// 按构建确定的交付类型装配桌面应用。
#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let application = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .setup(|app| {
            #[cfg(not(feature = "bundled-backend"))]
            let endpoint = {
                let configuration_path = app.path().app_config_dir()?.join("connection.json");
                BackendEndpoint::load_remote(&configuration_path)?
            };

            #[cfg(feature = "bundled-backend")]
            let (backend, address) = {
                let resources = app.path().resource_dir()?;
                let application_data = app.path().app_data_dir()?;
                let java_name = if cfg!(windows) { "java.exe" } else { "java" };

                let java = resources.join("runtime").join("bin").join(java_name);
                let jar = resources.join("backend").join("linkssh-backend.jar");

                LocalBackendProcess::spawn(&java, &jar, &application_data)?
            };

            #[cfg(feature = "bundled-backend")]
            let endpoint = BackendEndpoint::from_local(address)?;

            if !app.manage(endpoint) {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::AlreadyExists,
                    "Backend endpoint state is already initialized",
                )
                .into());
            }

            #[cfg(feature = "bundled-backend")]
            if !app.manage(Mutex::new(Some(backend))) {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::AlreadyExists,
                    "Local backend process state is already initialized",
                )
                .into());
            }

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            greet,
            get_backend_endpoint,
            get_backend_authorization
        ])
        .build(tauri::generate_context!())
        .expect("error while building tauri application");

    application.run(|_handle, _event| {
        #[cfg(feature = "bundled-backend")]
        if matches!(_event, tauri::RunEvent::Exit) {
            if let Some(state) = _handle.try_state::<Mutex<Option<LocalBackendProcess>>>() {
                let backend = {
                    let mut slot = match state.lock() {
                        Ok(slot) => slot,
                        Err(poisoned) => {
                            eprintln!(
                                "Local backend state lock was poisoned; recovering for cleanup"
                            );
                            poisoned.into_inner()
                        }
                    };

                    slot.take()
                };

                // 此时状态锁已经释放，不持锁等待 Java 退出。
                if let Some(mut backend) = backend {
                    if let Err(error) = backend.shutdown() {
                        eprintln!("Local backend shutdown failed: {error}");
                    }

                    // 离开作用域后执行 Drop，保留强制回收兜底。
                }
            }
        }
    });
}
