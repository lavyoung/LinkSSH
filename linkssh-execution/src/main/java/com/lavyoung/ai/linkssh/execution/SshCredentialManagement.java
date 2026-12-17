package com.lavyoung.ai.linkssh.execution;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshEndpoint;

/**
 * 提供 SSH 凭据的受控保存和删除能力。
 *
 * <p>调用方负责授权检查及原始秘密数组的清理。
 * 本门面不提供读取凭据正文的公开方法。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshCredentialManagement {

    /**
     * 为密码生成新引用并保存到受控存储。
     *
     * <p>不关联主机、不验证密码是否正确，也不建立 SSH 连接。
     * 不修改传入数组，调用方必须在结束后清零原数组，
     * 并且不得在本方法执行期间并发修改数组。</p>
     *
     * <p>密码不做 trim 或空白规范化，保留用户提供的实际内容。
     * 存储失败继续传播异常，不返回伪造引用、不自动重试。</p>
     *
     * @param password 短生命周期的 SSH 登录密码
     * @return 已成功保存的凭据引用
     * @throws NullPointerException 当密码数组为 null 时抛出
     * @throws RuntimeException     当受控存储无法完成保存时传播
     */
    CredentialReference savePassword(char[] password);

    /**
     * 保存新密码并关联到录入时指定的主机配置。
     *
     * <p>明确关联失败时清理本次新凭据；关联结果未知时保留凭据，
     * 不自动重试。不会覆盖其他已有凭据或授予主机信任。</p>
     *
     * @param hostId 需要配置密码的主机标识
     * @param expectedEndpoint 用户录入密码时对应的配置快照
     * @param password 登录密码，原数组由调用方清理
     * @return 主机凭据关联结果
     * @throws NullPointerException 当任一必需参数为空时抛出
     * @throws IllegalStateException 当明确拒绝后的凭据清理失败时抛出
     * @throws RuntimeException 当存储或关联发生异常时继续传播
     */
    HostManagement.CredentialAssociationResult configurePassword(HostId hostId, SshEndpoint expectedEndpoint, char[] password);

    /**
     * 删除指定引用对应的凭据。
     *
     * <p>供受控凭据管理或失败补偿使用。
     * 调用方必须先保证允许删除该引用，不能误删其他主机复用的凭据。
     * 不自动删除主机配置或断开会话。</p>
     *
     * @param reference 允许删除的凭据引用
     * @return 实际删除时为 true，不存在时为 false
     * @throws NullPointerException 当引用为 null 时抛出
     * @throws RuntimeException     当受控存储无法完成删除时传播
     */
    boolean delete(CredentialReference reference);
}
