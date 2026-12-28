package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 装配终端流登记、协调组件及生命周期策略。
 *
 * <p>当前只建立共享组件的依赖关系。生命周期检查、HTTP 接线及
 * WebSocket 路由就绪前，不通过本配置自动打开终端或启动流任务。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
@EnableConfigurationProperties(SshTerminalStreamProperties.class)
class SshTerminalStreamConfiguration {

    /**
     * 创建进程内唯一的终端流注册表。
     *
     * @param capacity 与 Execution 终端管理共用的容量配置，
     *                 包含打开中和清理未完成的流
     * @return 共享注册表
     * @throws IllegalArgumentException 容量不是正数
     */
    @Bean
    SshTerminalStreamRegistry sshTerminalStreamRegistry(@Value("${linkssh.ssh.terminal.max-terminals}") int capacity) {
        return new SshTerminalStreamRegistry(capacity);
    }

    /**
     * 创建复用共享注册表和 Execution 公开用例的流协调服务。
     *
     * @param registry  进程内共享的流登记与关闭协调组件
     * @param terminals 负责实际 SSH 终端的公开应用用例
     * @return 共享流协调服务
     * @throws NullPointerException 任一依赖为空
     */
    @Bean
    SshTerminalStreamService sshTerminalStreamService(SshTerminalStreamRegistry registry, SshTerminalManagement terminals) {
        return new SshTerminalStreamService(registry, terminals);
    }
}
