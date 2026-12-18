use serde::{Serialize, Serializer};

#[cfg(feature = "bundled-backend")]
use zeroize::Zeroizing;

/// 通过受控 IPC 临时传递的后端认证值。
///
/// 不派生 Debug 或 Clone，不记录或持久化。
/// 一体包持有可清理缓冲区，纯客户端没有本地认证材料。
pub(crate) struct BackendAuthorization {
    /// 本次本地实例的临时 Authorization 请求头值。
    #[cfg(feature = "bundled-backend")]
    value: Zeroizing<String>,
}

impl BackendAuthorization {
    /// 接管本地认证缓冲区，正常销毁时清理。
    #[cfg(feature = "bundled-backend")]
    pub(crate) fn local(value: Zeroizing<String>) -> Self {
        Self { value }
    }

    /// 表示纯客户端没有本地启动认证。
    ///
    /// 不代表外部服务不需要身份认证。
    #[cfg(not(feature = "bundled-backend"))]
    pub(crate) fn none() -> Self {
        Self {}
    }
}

impl Serialize for BackendAuthorization {
    /// 借用原生缓冲区序列化，避免预先复制为普通 String。
    ///
    /// 序列化器和 WebView 仍会产生必要的短期副本，
    /// 不保证这些副本能够可靠清零。
    fn serialize<S>(&self, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: Serializer,
    {
        #[cfg(feature = "bundled-backend")]
        {
            serializer.serialize_str(self.value.as_str())
        }

        #[cfg(not(feature = "bundled-backend"))]
        {
            serializer.serialize_none()
        }
    }
}
