package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 装配 Spring 管理的专用检查调度器与有界虚拟线程清理执行器。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
class SshTerminalTaskConfiguration {

    /**
     * 轻量固定延迟检查；生命周期所有者先取消任务，调度器随后销毁。
     */
    @Bean
    ThreadPoolTaskScheduler sshTerminalTaskScheduler(SshTerminalCleanupDiagnostics diagnostics) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ssh-terminal-check-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        scheduler.setAcceptTasksAfterContextClose(true);
        scheduler.setErrorHandler(diagnostics::recordLifecycleFailure);
        return scheduler;
    }

    /**
     * 无等待队列、满额明确拒绝，阶段低于流生命周期，保留停机提交窗口。
     */
    @Bean
    ThreadPoolTaskExecutor sshTerminalCleanupExecutor(
        @Value("${linkssh.ssh.terminal.max-terminals}") int capacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("ssh-terminal-cleanup-");
        executor.setVirtualThreads(true);
        executor.setCorePoolSize(0);
        executor.setMaxPoolSize(capacity);
        executor.setQueueCapacity(0);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setStrictEarlyShutdown(false);
        executor.setPhase(0);
        return executor;
    }
}
