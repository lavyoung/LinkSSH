mod backend_authorization;
mod backend_endpoint;
mod terminal_connection;
mod terminal_connections;
mod terminal_websocket;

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
use terminal_connections::TerminalConnections;

#[cfg(feature = "bundled-backend")]
use terminal_connections::TerminalFailure;

#[cfg(feature = "bundled-backend")]
use local_backend_process::LocalBackendProcess;
#[cfg(feature = "bundled-backend")]
use std::sync::Mutex;

/// 返回启动时验证过的非敏感后端地址。
#[tauri::command]
fn get_backend_endpoint(endpoint: tauri::State<'_, BackendEndpoint>) -> BackendEndpoint {
    endpoint.inner().clone()
}

/// 为主窗口提供当前实例的临时认证值，IPC 名称保持不变。
#[tauri::command]
fn get_backend_authorization<R: tauri::Runtime>(
    window: tauri::WebviewWindow<R>,
) -> Result<BackendAuthorization, String> {
    require_main_window(&window)?;

    load_backend_authorization(&window).map_err(|failure| {
        eprintln!(
            "Local backend authorization unavailable; kind={:?}",
            failure.kind()
        );
        "LOCAL_API.AUTHORIZATION_UNAVAILABLE".to_owned()
    })
}

/// 为主窗口提供当前本地实例的临时认证值。
/// HTTP 与原生 WS 共用的认证读取。
///
/// 同步锁只覆盖本地进程状态查询。
/// 内部保留原始 I/O 原因，对外协议在调用边界转换。
fn load_backend_authorization<R: tauri::Runtime>(
    window: &tauri::WebviewWindow<R>,
) -> std::io::Result<BackendAuthorization> {
    require_main_window(window).map_err(|_| {
        std::io::Error::new(std::io::ErrorKind::PermissionDenied, "Main window required")
    })?;

    #[cfg(feature = "bundled-backend")]
    {
        let state = window
            .try_state::<Mutex<Option<LocalBackendProcess>>>()
            .ok_or_else(|| {
                std::io::Error::new(
                    std::io::ErrorKind::NotConnected,
                    "Local backend state unavailable",
                )
            })?;

        let mut slot = state
            .lock()
            .map_err(|_| std::io::Error::other("Local backend state lock is poisoned"))?;

        let backend = slot.as_mut().ok_or_else(|| {
            std::io::Error::new(
                std::io::ErrorKind::NotConnected,
                "Local backend unavailable",
            )
        })?;

        Ok(BackendAuthorization::local(backend.authorization_header()?))
    }

    #[cfg(not(feature = "bundled-backend"))]
    {
        Ok(BackendAuthorization::none())
    }
}

/// 从应用认证与可信窗口建立数据连接。
///
/// 返回后由连接所有者负责收尾。
/// 本函数不是 IPC 命令，不把原始 socket 返回 WebView。
/// 握手期间不持有本地后端状态锁。
///
/// 原始技术原因保留在内部结果，
/// 后续最终边界负责脱敏记录与错误转换。
async fn connect_terminal_websocket<R: tauri::Runtime>(
    window: &tauri::WebviewWindow<R>,
    endpoint: &BackendEndpoint,
    terminal_id: &str,
) -> std::io::Result<terminal_websocket::TerminalWebSocket> {
    require_main_window(window).map_err(|_| {
        std::io::Error::new(std::io::ErrorKind::PermissionDenied, "Main window required")
    })?;

    #[cfg(feature = "bundled-backend")]
    {
        let authorization = load_backend_authorization(window)?
            .into_websocket_header()
            .map_err(|cause| std::io::Error::new(std::io::ErrorKind::InvalidData, cause))?;

        let origin = window
            .url()
            .map_err(std::io::Error::other)?
            .origin()
            .ascii_serialization();

        if origin == "null" {
            return Err(std::io::Error::new(
                std::io::ErrorKind::Unsupported,
                "Application origin is not configured",
            ));
        }

        terminal_websocket::connect(endpoint, terminal_id, &origin, authorization).await
    }

    #[cfg(not(feature = "bundled-backend"))]
    {
        let _ = (endpoint, terminal_id);

        Err(std::io::Error::new(
            std::io::ErrorKind::Unsupported,
            "Remote terminal authentication is not configured",
        ))
    }
}

/// 将认证查询限定到应用主窗口。
///
/// 窗口身份由 Tauri 注入，不读取前端自报的标签。
fn require_main_window<R: tauri::Runtime>(window: &tauri::WebviewWindow<R>) -> Result<(), String> {
    if window.label() != "main" {
        return Err("LOCAL_API.REQUEST_REJECTED".to_owned());
    }

    Ok(())
}

#[tauri::command]
fn greet(name: &str) -> String {
    format!("Hello, {}! You've been greeted from Rust!", name)
}

/// 生产和测试共用同一份 IPC 注册表，避免测试遗漏实际命令装配。
fn desktop_commands<R: tauri::Runtime>() -> impl Fn(tauri::ipc::Invoke<R>) -> bool + Send + Sync + 'static {
    tauri::generate_handler![
        greet,
        get_backend_endpoint,
        get_backend_authorization,
        terminal_connections::open_terminal_stream,
        terminal_connections::send_terminal_message,
        terminal_connections::consume_terminal_delivery,
        terminal_connections::close_terminal_stream
    ]
}

/// 只协调桌面退出，不持有第二份终端状态。
/// @author lavyoung
/// @version 0.1.0
#[derive(Default)]
struct DesktopExit {
    started: std::sync::atomic::AtomicBool,
    ready: std::sync::atomic::AtomicBool,
}

/// 原生任务先退出，再在阻塞任务中等待 Java；主事件循环保持可处理窗口请求。
fn begin_desktop_exit(handle: &tauri::AppHandle, code: Option<i32>) {
    use std::sync::atomic::Ordering;

    let exit = handle.state::<DesktopExit>();
    if exit.started.swap(true, Ordering::AcqRel) {
        return;
    }

    let app = handle.clone();
    tauri::async_runtime::spawn(async move {
        let connections = app.state::<TerminalConnections>().inner().clone();
        if let Err(_failure) = connections.shutdown().await {
            // 故障已在诊断边界记录，不重复打印异常栈。
            eprintln!("Native terminal shutdown was not fully successful");
        }

        #[cfg(feature = "bundled-backend")]
        {
            let backend_app = app.clone();
            if let Err(raw) = tauri::async_runtime::spawn_blocking(move || {
                shutdown_local_backend(&backend_app);
            }).await {
                TerminalFailure::record(&std::io::Error::other(raw), "backend-shutdown-task");
            }
        }

        app.state::<DesktopExit>().ready.store(true, Ordering::Release);
        app.exit(code.unwrap_or(0));
    });
}

#[cfg(feature = "bundled-backend")]
fn shutdown_local_backend(handle: &tauri::AppHandle) {
    if let Some(state) = handle.try_state::<Mutex<Option<LocalBackendProcess>>>() {
        let backend = {
            let mut slot = state.lock().unwrap_or_else(|poisoned| {
                eprintln!("Local backend state lock poisoned; recovering for cleanup");
                poisoned.into_inner()
            });
            slot.take()
        };

        // 不持锁等待 Java；Drop 继续保留强制回收兜底。
        if let Some(mut backend) = backend {
            if let Err(raw) = backend.shutdown() {
                TerminalFailure::record(&raw, "backend-shutdown");
            }
        }
    }
}

/// 按构建确定的交付类型装配桌面应用。
#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let application = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .manage(TerminalConnections::new())
        .manage(DesktopExit::default())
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
        .invoke_handler(desktop_commands())
        .build(tauri::generate_context!())
        .expect("error while building tauri application");

    application.run(|handle, event| {
        match event {
            tauri::RunEvent::WindowEvent {
                label,
                event: tauri::WindowEvent::Destroyed,
                ..
            } if label == "main" => {
                handle.state::<TerminalConnections>().stop();
                begin_desktop_exit(handle, None);
            }
            tauri::RunEvent::ExitRequested { code, api, .. } => {
                if !handle.state::<DesktopExit>().ready
                    .load(std::sync::atomic::Ordering::Acquire)
                {
                    api.prevent_exit();
                    begin_desktop_exit(handle, code);
                }
            }
            tauri::RunEvent::Exit => {
                // 正常路径已在 ExitRequested 等待；异常退出也停止接入并尝试回收后端。
                handle.state::<TerminalConnections>().stop();
                #[cfg(feature = "bundled-backend")]
                shutdown_local_backend(handle);
            }
            _ => {}
        }
    });
}
