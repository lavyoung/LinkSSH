package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 装配终端检查、读写和清理任务使用的 Spring 资源。
 *
 * <p>读写与清理使用独立执行器，避免阻塞 I/O 占满清理资源。
 * 执行器只限制工作线程，不代替每条流的任务登记和实际退出确认。</p>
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
     * 为每条流的一个输入任务和一个输出任务提供全局工作线程上限。
     *
     * @param capacity 复用终端容量，不允许溢出后扩大或取消限额
     * @return 无等待队列的专用读写执行器，由 Spring 初始化和销毁
     * @throws ArithmeticException 两个方向的总容量超出 int 范围
     */
    @Bean
    ThreadPoolTaskExecutor sshTerminalIoExecutor(@Value("${linkssh.ssh.terminal.max-terminals}") int capacity) {
        return terminalExecutor("ssh-terminal-io-", Math.multiplyExact(capacity, 2));
    }

    /**
     * 为清理保留独立工作线程，读写满额时仍可提交资源回收。
     *
     * @param capacity 复用终端容量
     * @return 无等待队列的专用清理执行器，由 Spring 初始化和销毁
     */
    @Bean
    ThreadPoolTaskExecutor sshTerminalCleanupExecutor(@Value("${linkssh.ssh.terminal.max-terminals}") int capacity) {
        return terminalExecutor("ssh-terminal-cleanup-", capacity);
    }

    /**
     * 共用虚拟线程、有界并发和拒绝策略，不创建额外任务管理组件。
     *
     * @param threadNamePrefix 表达任务职责的线程名前缀
     * @param capacity         同时执行的任务上限
     * @return 尚未初始化的执行器，生命周期交由 Spring 管理
     * @throws IllegalArgumentException 容量非正
     */
    private static ThreadPoolTaskExecutor terminalExecutor(String threadNamePrefix, int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Terminal executor capacity must be positive");
        }
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix(threadNamePrefix);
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
