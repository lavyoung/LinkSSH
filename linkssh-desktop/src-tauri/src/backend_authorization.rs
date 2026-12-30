use serde::{Serialize, Serializer};
use tokio_tungstenite::tungstenite::http::header::{HeaderValue, InvalidHeaderValue};

#[cfg(feature = "bundled-backend")]
use zeroize::Zeroizing;

/// 通过受控 IPC 临时传递的后端认证值。
///
/// 不派生 Debug 或 Clone，不记录或持久化。
/// HTTP 序列化与原生 WS 请求头转换共用同一认证来源。
///
/// @author lavyoung
/// @version 0.1.0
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
    /// 不表示远程服务允许匿名访问。
    #[cfg(not(feature = "bundled-backend"))]
    pub(crate) fn none() -> Self {
        Self {}
    }

    /// 消费本次认证对象，转换为原生握手所需的请求头。
    ///
    /// 转换结束后释放并清理原来的 Zeroizing 缓冲区。
    /// HeaderValue 内仍有必要副本，敏感标记不保证内存清零。
    ///
    /// # Errors
    ///
    /// 包含换行等非法请求头字节时返回错误，
    /// 不降级为无认证请求。
    pub(crate) fn into_websocket_header(self) -> Result<Option<HeaderValue>, InvalidHeaderValue> {
        #[cfg(feature = "bundled-backend")]
        {
            let mut value = HeaderValue::from_str(self.value.as_str())?;
            value.set_sensitive(true);
            Ok(Some(value))
        }

        #[cfg(not(feature = "bundled-backend"))]
        {
            Ok(None)
        }
    }
}

impl Serialize for BackendAuthorization {
    /// 借用缓冲区序列化。
    ///
    /// 序列化器和 WebView 产生的副本不保证可靠清零。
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
