package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.SshSessionApplicationService;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialResolverPort;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshSessionPort;
import com.lavyoung.ai.linkssh.host.HostManagement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.time.Duration;

/**
 * 装配由 Spring 管理生命周期的 SSH 会话适配器。
 *
 * <p>当前在 desktop-local Profile 下启用，使用已经装配的凭据解析端口。
 * 客户端安全配置、会话管理和资源释放仍由现有适配器负责。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
public class SshSessionConfiguration {

    /**
     * 创建由 Spring 统一启动和关闭的 SSH 会话适配器。
     *
     * <p>初始化时启动底层客户端，销毁时关闭已注册会话和客户端资源。
     * 适配器仅取得只读凭据解析能力。</p>
     *
     * @param credentialResolver 按引用解析短生命周期凭据的端口
     * @return 由 Spring 管理启停的 SSH 会话适配器
     * @throws NullPointerException 当凭据解析端口为 {@code null} 时抛出
     */
    @Bean(initMethod = "start", destroyMethod = "close")
    ApacheMinaSshSessionAdapter sshSessionPort(SshCredentialResolverPort credentialResolver) {
        return new ApacheMinaSshSessionAdapter(credentialResolver);
    }

    /**
     * 装配供入站适配器调用的 SSH 会话门面。
     *
     * @param hostManagement 主机配置公开门面
     * @param sessionPort 已装配的 SSH 会话端口
     * @return SSH 会话应用用例
     * @throws NullPointerException 当任一依赖为 {@code null} 时抛出
     */
    @Bean
    SshSessionManagement sshSessionManagement(HostManagement hostManagement, SshSessionPort sessionPort,
                                              @Value("${linkssh.ssh.max-sessions}") int capacity,
                                              @Value("${linkssh.ssh.timeouts.close}") Duration cleanupTimeout) {
        return new SshSessionApplicationService(hostManagement, sessionPort, capacity, cleanupTimeout);
    }
}
