package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

/**
 * 定义凭据存储失败的稳定分类，供内部诊断及协议错误映射使用。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public enum CredentialStoreFailure {
    /**
     * 平台安全存储无法提供服务。
     */
    STORAGE_UNAVAILABLE,
    /**
     * 目录或平台访问权限不足。
     */
    ACCESS_DENIED,
    /**
     * 文件、路径或正文不符合格式要求。
     */
    INVALID_FORMAT,
    /**
     * GCM 认证失败，可能涉及密钥、UUID 或密文不匹配。
     */
    AUTHENTICATION_FAILED,
    /**
     * 已有密文对应的 DEK 丢失。
     */
    KEY_MISSING,
    /**
     * 平台存储返回了非法长度的 DEK。
     */
    INVALID_KEY,
    /**
     * 文件系统读写失败。
     */
    IO_FAILURE,
    /**
     * 文件系统无法执行原子移动。
     */
    ATOMIC_MOVE_UNSUPPORTED,
    /**
     * 平台不支持要求的权限或文件操作。
     */
    OPERATION_UNSUPPORTED,
    /**
     * 密码学实现无法完成操作。
     */
    CRYPTO_FAILURE,
    /**
     * 临时文件清理失败。
     */
    CLEANUP_FAILED
}
