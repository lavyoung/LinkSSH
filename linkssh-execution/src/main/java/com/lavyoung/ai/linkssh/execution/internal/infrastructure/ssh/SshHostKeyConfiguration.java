package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.SshHostKeyApplicationService;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshHostKeyProbePort;
import com.lavyoung.ai.linkssh.host.HostManagement;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 装配服务器公钥探测与首次信任确认能力。
 *
 * <p>当前随 desktop-local 运行配置启用。
 * 探测端口和应用门面均为 Spring 单例，共享各自的容量限制和确认记录。</p>
 *
 * <p>创建 Bean 时不连接服务器。
 * 每次探测所需的 SSH 客户端由探测适配器创建和关闭。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
public class SshHostKeyConfiguration {

    /**
     * 创建具有并发限制的服务器公钥探测适配器。
     *
     * <p>仅获取服务器公钥，不读取登录凭据或进行用户认证。</p>
     *
     * @return 默认允许四个并发探测任务的适配器
     */
    @Bean
    ApacheMinaHostKeyProbeAdapter sshHostKeyProbePort() {
        return new ApacheMinaHostKeyProbeAdapter();
    }

    /**
     * 装配供入站适配器调用的主机信任管理门面。
     *
     * @param hostManagement 主机配置查询和信任保存的公开门面
     * @param probePort      服务器公钥探测端口
     * @return 持有短期确认记录的单例应用服务
     * @throws NullPointerException 当任一依赖为空时抛出
     */
    @Bean
    SshHostKeyManagement sshHostKeyManagement(HostManagement hostManagement, SshHostKeyProbePort probePort) {
        return new SshHostKeyApplicationService(hostManagement, probePort);
    }
}
