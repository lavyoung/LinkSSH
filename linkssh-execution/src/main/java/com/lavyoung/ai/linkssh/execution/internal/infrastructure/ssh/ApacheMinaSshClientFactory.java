package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.auth.keyboard.UserInteraction;
import org.apache.sshd.client.auth.password.PasswordIdentityProvider;
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver;
import org.apache.sshd.common.keyprovider.KeyIdentityProvider;

/**
 * 创建满足 LinkSSH 安全基线的 Apache MINA SSH 客户端。
 *
 * <p>显式使用统一的 MINA 网络传输，不读取用户目录中的 SSH 配置或默认
 * 私钥，不允许交互式认证，并强制校验服务器指纹。连接凭据由 Execution
 * 上下文按凭据引用显式提供。</p>
 *
 * <p>该工厂只负责配置，不启动或关闭客户端；
 * 客户端生命周期由创建它的基础设施适配器负责。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 * @since 0.1.0
 */
final class ApacheMinaSshClientFactory {

    private ApacheMinaSshClientFactory() {
    }

    /**
     * 创建尚未启动且已应用网络传输与安全配置的客户端。
     * SSH 基础设施适配器
     * → ApacheMinaSshClientFactory.create()
     * → SshIoTransport.newFactory()
     * → 客户端使用 MINA 传输建立连接
     *
     * @return 配置完成但尚未启动的 SSH 客户端
     */
    static SshClient create() {
        SshClient client = SshClient.setUpDefaultClient();
        // 每个客户端使用独立的传输工厂，由客户端管理底层网络资源。
        client.setIoServiceFactoryFactory(SshIoTransport.newFactory());
        // 拒绝指纹不匹配的服务器
        client.setServerKeyVerifier(new PinnedHostKeyVerifier());
        // 不隐式读取个人 ~/.ssh/config
        client.setHostConfigEntryResolver(HostConfigEntryResolver.EMPTY);
        // 不自动尝试个人默认密码或私钥
        client.setKeyIdentityProvider(KeyIdentityProvider.EMPTY_KEYS_PROVIDER);
        client.setPasswordIdentityProvider(PasswordIdentityProvider.EMPTY_PASSWORDS_PROVIDER);
        // 禁止底层库弹出或等待交互式认证
        client.setUserInteraction(UserInteraction.NONE);
        return client;
    }
}
