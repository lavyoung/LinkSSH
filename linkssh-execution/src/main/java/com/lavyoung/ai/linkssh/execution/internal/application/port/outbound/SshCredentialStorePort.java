package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import com.lavyoung.ai.linkssh.host.CredentialReference;

/**
 * 定义 SSH 凭据正文的受控存储端口。
 *
 * <p>该端口扩展只读的 {@link SshCredentialResolverPort}，供凭据管理用例保存、
 * 替换和删除凭据。SSH 会话仍只依赖只读解析端口，不应获得修改凭据的能力。</p>
 *
 * <p>具体适配器可以使用操作系统密钥链或服务端 Vault。数据库、日志、异常、
 * Prompt 和审计正文不得保存或输出凭据正文。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshCredentialStorePort extends SshCredentialResolverPort {

    /**
     * 保存或替换指定引用对应的 SSH 凭据。
     *
     * <p>引用已存在时必须完整替换原凭据。适配器必须在方法返回前完成必要复制，
     * 不得持有传入的凭据对象或其临时数组，也不得替调用方关闭凭据对象。</p>
     *
     * @param reference          凭据的稳定引用
     * @param credentialMaterial 需要保存的短生命周期凭据材料
     * @throws NullPointerException 当引用或凭据材料为 {@code null} 时抛出
     */
    void store(CredentialReference reference, SshCredentialMaterial credentialMaterial);

    /**
     * 删除指定引用对应的凭据正文。
     *
     * <p>删除操作必须具备幂等性。引用不存在时不视为异常。</p>
     *
     * @param reference 需要删除的凭据引用
     * @return 实际删除了凭据时返回 {@code true}；引用不存在时返回 {@code false}
     * @throws NullPointerException 当凭据引用为 {@code null} 时抛出
     */
    boolean delete(CredentialReference reference);

}
