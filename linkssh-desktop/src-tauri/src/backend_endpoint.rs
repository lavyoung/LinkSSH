use serde::Serialize;
use std::io;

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
    /// 本方法只在一体包中编译。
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
    /// 复用配置读取器的大小限制及 URL 校验。
    /// 本方法只在纯客户端包中编译。
    ///
    /// # Errors
    ///
    /// 配置读取或校验失败时传播原始错误，不回退本地地址。
    #[cfg(not(feature = "bundled-backend"))]
    pub(crate) fn load_remote(configuration_path: &Path) -> io::Result<Self> {
        let configuration =
            RemoteBackendConfiguration::load(configuration_path)?;

        Ok(Self {
            base_url: configuration.base_url().as_str().to_owned(),
        })
    }
}
