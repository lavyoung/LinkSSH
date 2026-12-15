package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import java.io.Serial;

/**
 * 表示受控凭据存储当前无法完成请求。
 *
 * <p>系统密钥链不可用、访问被拒绝、凭据文件损坏，或者已有密文对应的
 * 加密密钥丢失时，适配器通过该异常报告失败。</p>
 *
 * <p>异常使用固定消息，避免泄漏凭据、加密密钥、文件路径和底层平台细节。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class CredentialStoreUnavailableException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建不包含凭据正文或底层平台细节的存储失败异常。
     */
    public CredentialStoreUnavailableException() {
        super("Credential store is unavailable");
    }

}
