package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 装配终端流专用的周期检查与有界清理任务组件。
 *
 * <p>调度线程只检查状态及提交任务，阻塞清理由独立执行器处理。
 * 本配置不登记周期任务，也不打开或关闭 SSH 终端。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
class SshTerminalTaskConfiguration {

    /**
     * 清理执行器的生命周期阶段。
     * 后续流生命周期所有者应使用更高阶段，先停止接收并完成流收尾。
     */
    private static final int CLEANUP_PHASE = 0;

    /**
     * 创建不承担阻塞 I/O 的周期检查调度器。
     *
     * <p>取消的任务及时移出队列。关闭延后到 Bean 销毁，
     * 后续流生命周期所有者须先取消自己的周期任务。</p>
     *
     * @return 由 Spring 初始化和销毁的专用调度器
     */
    @Bean
    ThreadPoolTaskScheduler sshTerminalTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ssh-terminal-check-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        scheduler.setAcceptTasksAfterContextClose(true);
        return scheduler;
    }

    /**
     * 创建使用虚拟工作线程的有限并发清理执行器。
     *
     * <p>容量复用终端数量配置，不设置等待队列。满额时抛出拒绝异常，
     * 由提交方保留流登记并处理，不在调用线程执行清理。
     * 停机时允许更高阶段的流所有者继续提交必要收尾任务。</p>
     *
     * @param capacity 与现有终端配置一致的最大清理并发数
     * @return 由 Spring 初始化、协调停止和销毁的清理执行器
     * @throws IllegalArgumentException 容量不是正数，初始化时拒绝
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
        executor.setPhase(CLEANUP_PHASE);
        return executor;
    }
}
