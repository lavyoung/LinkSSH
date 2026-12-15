package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import com.lavyoung.ai.linkssh.host.CredentialReference;

import java.util.Optional;

/**
 * 定义按凭据引用临时解析 SSH 凭据材料的出站端口。
 *
 * <p>具体适配器从受控凭据存储读取凭据，并以具有明确生命周期的材料对象返回。
 * 凭据正文不得进入日志、异常、Prompt 或审计正文。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshCredentialResolverPort {

    /**
     * 按引用解析一份新的短生命周期凭据材料。
     *
     * <p>每次成功调用都必须返回由调用方独占的新对象。调用方必须在使用完成后
     * 调用 {@link SshCredentialMaterial#close()}，解析器不得缓存凭据正文。</p>
     *
     * <p>确认凭据不存在时返回空结果。存储不可用、访问被拒绝、文件损坏，
     * 或已有密文对应的加密密钥丢失时，必须报告存储失败。</p>
     *
     * @param reference 需要解析的凭据引用
     * @return 新的凭据材料；确认凭据不存在时返回空结果
     * @throws NullPointerException                当凭据引用为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当凭据存储无法完成解析时抛出
     */
    Optional<SshCredentialMaterial> resolve(CredentialReference reference);
}
