package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.TaskScheduler;

import java.time.Duration;

/**
 * 装配共享流登记、清理协调器与生命周期所有者。
 *
 * <p>生命周期暂不自动启动，不改变当前 HTTP 直接调用 Execution 的路径。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
@EnableConfigurationProperties(SshTerminalStreamProperties.class)
class SshTerminalStreamConfiguration {
    /**
     * 创建进程内唯一流登记，包含打开中和清理失败的流。
     */
    @Bean
    SshTerminalStreamRegistry sshTerminalStreamRegistry(
        @Value("${linkssh.ssh.terminal.max-terminals}") int capacity) {
        return new SshTerminalStreamRegistry(capacity);
    }

    /**
     * 流服务只通过 Execution 公开用例操作真实终端。
     */
    @Bean
    SshTerminalStreamService sshTerminalStreamService(
        SshTerminalStreamRegistry registry, SshTerminalManagement terminals) {
        return new SshTerminalStreamService(registry, terminals);
    }

    /**
     * 完整任务与结果由同一个协调器持有，复用专用执行器及现有清理预算。
     */
    @Bean
    SshTerminalCleanupCoordinator sshTerminalCleanupCoordinator(
        @Value("${linkssh.ssh.terminal.max-terminals}") int capacity,
        @Value("${linkssh.ssh.terminal.timeouts.close}") Duration cleanupTimeout,
        @Qualifier("sshTerminalCleanupExecutor") AsyncTaskExecutor executor,
        SshTerminalStreamService streams, SshTerminalCleanupDiagnostics diagnostics) {
        return new SshTerminalCleanupCoordinator(capacity, cleanupTimeout, executor, streams, diagnostics);
    }

    /**
     * 检查、停机封闭与排空共享同一生命周期对象。
     */
    @Bean
    SshTerminalStreamLifecycle sshTerminalStreamLifecycle(
        SshTerminalStreamRegistry registry, SshTerminalCleanupCoordinator cleanup,
        @Qualifier("sshTerminalTaskScheduler") TaskScheduler scheduler,
        SshTerminalCleanupDiagnostics diagnostics, SshTerminalStreamProperties properties) {
        return new SshTerminalStreamLifecycle(registry, cleanup, scheduler, diagnostics, properties);
    }
}
