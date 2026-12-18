mod backend_endpoint;

#[cfg(feature = "bundled-backend")]
mod local_api_session;
#[cfg(feature = "bundled-backend")]
mod local_backend_process;
#[cfg(feature = "bundled-backend")]
mod local_backend_ready;

#[cfg(not(feature = "bundled-backend"))]
mod remote_backend_configuration;

use backend_endpoint::BackendEndpoint;
use tauri::Manager;

#[cfg(feature = "bundled-backend")]
use local_backend_process::LocalBackendProcess;
#[cfg(feature = "bundled-backend")]
use std::sync::Mutex;

/// 返回启动时已经验证的后端地址快照。
///
/// 两种制品使用相同查询契约。
/// 不接受前端提交的路径或地址，不返回认证材料。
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

/// 按构建确定的交付类型装配并启动桌面应用。
#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let application = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .setup(|app| {
            #[cfg(not(feature = "bundled-backend"))]
            let endpoint = {
                let configuration_path = app
                    .path()
                    .app_config_dir()?
                    .join("connection.json");

                BackendEndpoint::load_remote(&configuration_path)?
            };

            #[cfg(feature = "bundled-backend")]
            let (backend, address) = {
                let resources = app.path().resource_dir()?;
                let application_data = app.path().app_data_dir()?;

                let java_name = if cfg!(windows) {
                    "java.exe"
                } else {
                    "java"
                };

                let java = resources
                    .join("runtime")
                    .join("bin")
                    .join(java_name);

                let jar = resources
                    .join("backend")
                    .join("linkssh-backend.jar");

                LocalBackendProcess::spawn(
                    &java,
                    &jar,
                    &application_data,
                )?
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
            get_backend_endpoint
        ])
        .build(tauri::generate_context!())
        .expect("error while building tauri application");

    application.run(|_handle, _event| {
        #[cfg(feature = "bundled-backend")]
        if matches!(_event, tauri::RunEvent::Exit) {
            if let Some(state) =
                _handle.try_state::<Mutex<Option<LocalBackendProcess>>>()
            {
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

                drop(backend);
            }
        }
    });
}
