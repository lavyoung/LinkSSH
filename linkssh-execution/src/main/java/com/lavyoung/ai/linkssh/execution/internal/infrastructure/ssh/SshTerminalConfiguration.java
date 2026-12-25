package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.SshTerminalApplicationService;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.time.Duration;

/**
 * 装配交互终端端口与由 Spring 管理销毁的终端应用服务。
 *
 * <p>沿用现有 SSH 会话配置的 desktop-local Profile。
 * 终端端口复用已经装配的会话适配器，不创建另一套 SSH 客户端。</p>
 *
 * <p>通过 Bean 参数建立依赖关系，使终端应用服务先于
 * SSH 会话适配器销毁，不依赖配置类扫描顺序。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
public class SshTerminalConfiguration {

    /**
     * 创建复用现有 SSH 连接的终端端口。
     *
     * @param sessions       已由 Spring 管理启停的 SSH 会话适配器
     * @param outputCapacity 单终端输出确认缓冲的字节容量
     * @param cleanupTimeout 失败补偿及父连接关闭后的清理预算
     * @return 终端出站端口
     * @throws NullPointerException     依赖或清理预算为空时抛出
     * @throws IllegalArgumentException 容量或清理预算非法时抛出
     */
    @Bean
    SshTerminalPort sshTerminalPort(ApacheMinaSshSessionAdapter sessions,
                                    @Value("${linkssh.ssh.terminal.output-buffer-bytes}") int outputCapacity,
                                    @Value("${linkssh.ssh.terminal.timeouts.close}") Duration cleanupTimeout) {
        return new ApacheMinaTerminalAdapter(sessions, outputCapacity, cleanupTimeout);
    }

    /**
     * 创建共享的终端应用服务，并在销毁时关闭其持有的终端。
     *
     * <p>返回具体实现类型，使生命周期方法明确可见；
     * 入站适配器仍通过 SshTerminalManagement 接口使用该 Bean。</p>
     *
     * @param sessions       带可信调用者归属校验的 SSH 会话门面
     * @param terminals      已装配的终端端口
     * @param capacity       打开中与活动终端共同占用的数量上限
     * @param cleanupTimeout 失败补偿及服务停止时的清理预算
     * @return 由 Spring 管理销毁的终端应用服务
     * @throws NullPointerException     依赖或清理预算为空时抛出
     * @throws IllegalArgumentException 容量或清理预算非法时抛出
     */
    @Bean(destroyMethod = "close")
    SshTerminalApplicationService sshTerminalManagement(SshSessionManagement sessions, SshTerminalPort terminals,
                                                        @Value("${linkssh.ssh.terminal.max-terminals}") int capacity,
                                                        @Value("${linkssh.ssh.terminal.timeouts.close}") Duration cleanupTimeout) {
        return new SshTerminalApplicationService(sessions, terminals, capacity, cleanupTimeout);
    }
}
