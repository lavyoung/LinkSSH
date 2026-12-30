use serde::Serialize;
use std::io;
use tauri::Url;
use uuid::Uuid;

#[cfg(feature = "bundled-backend")]
use std::net::{Ipv4Addr, SocketAddrV4};

#[cfg(not(feature = "bundled-backend"))]
use crate::remote_backend_configuration::RemoteBackendConfiguration;
#[cfg(not(feature = "bundled-backend"))]
use std::path::Path;

/// 提供给客户端请求层的后端地址契约。
///
/// 只包含非敏感服务地址，不携带令牌、凭据或进程信息。
/// 地址来源由制品类型确定，不提供运行时模式切换。
#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct BackendEndpoint {
    /// 服务根地址，保留远程部署的反向代理路径前缀。
    base_url: String,
}

impl BackendEndpoint {
    /// 从本次内置后端报告的监听地址创建 Endpoint。
    ///
    /// address 必须来自受控子进程的就绪通知。
    ///
    /// # Errors
    ///
    /// 地址不是 IPv4 环回地址或端口为零时返回 InvalidInput。
    #[cfg(feature = "bundled-backend")]
    pub(crate) fn from_local(address: SocketAddrV4) -> io::Result<Self> {
        if *address.ip() != Ipv4Addr::LOCALHOST || address.port() == 0 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Bundled backend requires an IPv4 loopback address and nonzero port",
            ));
        }

        Ok(Self {
            base_url: format!("http://{address}"),
        })
    }

    /// 从外部配置文件创建纯客户端 Endpoint。
    ///
    /// configuration_path 由原生组合根指定。
    /// 配置读取和地址校验复用现有实现。
    ///
    /// # Errors
    ///
    /// 配置读取或校验失败时传播原始错误，不回退本地地址。
    #[cfg(not(feature = "bundled-backend"))]
    pub(crate) fn load_remote(configuration_path: &Path) -> io::Result<Self> {
        let configuration = RemoteBackendConfiguration::load(configuration_path)?;

        Ok(Self {
            base_url: configuration.base_url().as_str().to_owned(),
        })
    }

    /// 从可信服务根地址派生指定终端的数据连接地址。
    ///
    /// 保留主机、端口和部署前缀，只转换协议并追加固定路由。
    /// terminal_id 必须是后端返回的小写标准 UUID。
    ///
    /// # Errors
    ///
    /// 标识或服务根地址不符合约束时返回 InvalidInput。
    pub(crate) fn terminal_stream_url(&self, terminal_id: &str) -> io::Result<Url> {
        let terminal = Uuid::try_parse(terminal_id)
            .map_err(|cause| io::Error::new(io::ErrorKind::InvalidInput, cause))?;

        if terminal.hyphenated().to_string() != terminal_id {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Canonical terminal UUID required",
            ));
        }

        let mut url = Url::parse(self.base_url.trim_end_matches('/'))
            .map_err(|cause| io::Error::new(io::ErrorKind::InvalidInput, cause))?;

        let scheme = match url.scheme() {
            "http" => "ws",
            "https" => "wss",
            _ => {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidInput,
                    "HTTP backend required",
                ));
            }
        };

        url.set_scheme(scheme)
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "Invalid terminal scheme"))?;

        url.path_segments_mut()
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "Invalid backend path"))?
            .pop_if_empty()
            .extend(["api", "ssh-terminals", terminal_id, "stream"]);

        Ok(url)
    }
}
