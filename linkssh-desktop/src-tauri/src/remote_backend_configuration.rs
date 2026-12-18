use serde::Deserialize;
use std::fs::File;
use std::io::{self, Read};
use std::path::Path;
use tauri::Url;

/// 外部连接配置的最大字节数。
const MAX_CONFIGURATION_BYTES: u64 = 8 * 1024;

/// 纯客户端使用的外部服务配置。
///
/// 只保存非敏感服务地址，不保存认证材料。
/// 本类型仅在纯客户端制品中编译。
pub(crate) struct RemoteBackendConfiguration {
    /// 服务根地址，可以包含反向代理路径前缀。
    base_url: Url,
}

/// 配置文件的数据结构，拒绝拼错或规划外的字段。
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfigurationDocument {
    /// 用户部署的 LinkSSH 服务根地址。
    base_url: String,
}

impl RemoteBackendConfiguration {
    /// 从指定文件读取并验证外部服务配置。
    ///
    /// path 由可信原生组合根指定，后续装配到应用配置目录。
    /// 配置缺失或无效时直接失败，不回退到本地地址。
    ///
    /// # Errors
    ///
    /// 文件访问失败时保留原始 I/O 错误；
    /// 文件过大、JSON 或服务地址无效时返回 InvalidData。
    pub(crate) fn load(path: &Path) -> io::Result<Self> {
        let file = File::open(path)?;
        let mut bytes = Vec::new();

        file.take(MAX_CONFIGURATION_BYTES + 1)
            .read_to_end(&mut bytes)?;

        if bytes.len() as u64 > MAX_CONFIGURATION_BYTES {
            return Err(invalid_configuration(
                "Remote backend configuration exceeds size limit",
            ));
        }

        let document: ConfigurationDocument =
            serde_json::from_slice(&bytes)
                .map_err(|cause| io::Error::new(io::ErrorKind::InvalidData, cause))?;

        let base_url = Url::parse(document.base_url.trim())
            .map_err(|cause| io::Error::new(io::ErrorKind::InvalidData, cause))?;

        if !matches!(base_url.scheme(), "http" | "https")
            || base_url.host_str().is_none()
        {
            return Err(invalid_configuration(
                "Remote backend requires an HTTP or HTTPS service URL",
            ));
        }

        if !base_url.username().is_empty()
            || base_url.password().is_some()
            || base_url.query().is_some()
            || base_url.fragment().is_some()
        {
            return Err(invalid_configuration(
                "Remote backend URL must not contain user information, query or fragment",
            ));
        }

        Ok(Self { base_url })
    }

    /// 返回已经验证的服务根地址。
    ///
    /// 调用方必须保留其反向代理路径前缀。
    /// 该地址不代表服务已通过连接或身份认证验证。
    pub(crate) fn base_url(&self) -> &Url {
        &self.base_url
    }
}

/// 创建不回显配置正文的校验错误。
fn invalid_configuration(message: &'static str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message)
}
