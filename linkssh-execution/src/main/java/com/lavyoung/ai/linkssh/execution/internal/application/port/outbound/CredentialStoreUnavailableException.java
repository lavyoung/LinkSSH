package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import java.io.Serial;
import java.util.Objects;

/**
 * 表示受控凭据存储当前无法完成请求。
 *
 * <p>系统密钥链不可用、访问被拒绝、凭据文件损坏，或者已有密文对应的
 * 加密密钥丢失时，适配器通过该异常报告失败。</p>
 *
 * <p>顶层消息固定，失败原因由稳定分类表达。内部 cause 可以包含平台细节，
 * 只能通过脱敏诊断记录，协议适配器不得序列化原始异常链。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class CredentialStoreUnavailableException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 当前失败的稳定分类。 */
    private final CredentialStoreFailure reason;

    /**
     * 创建不包含凭据正文或底层平台细节的存储失败异常。
     */
    public CredentialStoreUnavailableException() {
        this(CredentialStoreFailure.STORAGE_UNAVAILABLE, null);
    }

    /**
     * 创建保留内部原因的存储失败异常。
     *
     * @param cause 内部原因，可为 {@code null}
     */
    public CredentialStoreUnavailableException(Throwable cause) {
        this(CredentialStoreFailure.STORAGE_UNAVAILABLE, cause);
    }

    /**
     * 创建具有明确失败分类的异常。
     *
     * @param reason 稳定失败分类
     * @throws NullPointerException 当分类为 {@code null} 时抛出
     */
    public CredentialStoreUnavailableException(CredentialStoreFailure reason) {
        this(reason, null);
    }

    /**
     * 创建具有稳定分类、固定消息和内部原因的异常。
     *
     * @param reason 稳定失败分类
     * @param cause 内部原因，可为 {@code null}
     * @throws NullPointerException 当分类为 {@code null} 时抛出
     */
    public CredentialStoreUnavailableException(CredentialStoreFailure reason, Throwable cause) {
        super("Credential store is unavailable", cause);
        this.reason = Objects.requireNonNull(reason, "Credential failure reason must not be null");
    }

    /**
     * 返回不包含秘密或平台消息的失败分类。
     *
     * @return 稳定失败分类
     */
    public CredentialStoreFailure reason() {
        return reason;
    }
}
