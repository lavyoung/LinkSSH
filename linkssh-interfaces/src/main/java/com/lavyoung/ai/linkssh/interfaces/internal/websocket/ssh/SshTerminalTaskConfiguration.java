package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.task.AsyncTaskExecutor;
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

    /**
     * 创建所有清理提交方共用的任务登记组件。
     *
     * @param capacity 与终端和清理执行器共用的容量配置
     * @return 共享的清理任务登记组件
     * @throws IllegalArgumentException 容量不是正数
     */
    @Bean
    SshTerminalCleanupTasks sshTerminalCleanupTasks(
        @Value("${linkssh.ssh.terminal.max-terminals}") int capacity) {
        return new SshTerminalCleanupTasks(capacity);
    }

    /**
     * 创建使用专用清理执行器的共享提交组件。
     *
     * @param tasks    共享任务登记，防止同一操作被重复提交
     * @param executor 明确选择的清理执行器，不使用检查调度器
     * @return 共享清理提交组件
     * @throws NullPointerException 任一依赖为空
     */
    @Bean
    SshTerminalCleanupDispatcher sshTerminalCleanupDispatcher(
        SshTerminalCleanupTasks tasks,
        @Qualifier("sshTerminalCleanupExecutor") AsyncTaskExecutor executor) {
        return new SshTerminalCleanupDispatcher(tasks, executor);
    }

    /**
     * 创建所有清理提交与收集方共用的有界结果登记。
     *
     * @param capacity    与现有终端容量共用的结果位置上限
     * @param diagnostics 已装配的终端清理最终诊断组件
     * @return 共享的结果登记组件，不自动提交任务或启动扫描
     * @throws IllegalArgumentException 容量不是正数
     * @throws NullPointerException     诊断组件为空
     */
    @Bean
    SshTerminalCleanupResults sshTerminalCleanupResults(
        @Value("${linkssh.ssh.terminal.max-terminals}") int capacity,
        SshTerminalCleanupDiagnostics diagnostics) {
        return new SshTerminalCleanupResults(capacity, diagnostics);
    }

    /**
     * 创建所有清理触发方共用的统一提交入口。
     *
     * @param results    共享结果登记，先取得位置再提交任务
     * @param dispatcher 共享调度组件，复用任务去重和专用执行器
     * @return 共享的清理提交入口，不启动任务或周期检查
     * @throws NullPointerException 任一依赖为空
     */
    @Bean
    SshTerminalCleanupSubmission sshTerminalCleanupSubmission(
        SshTerminalCleanupResults results, SshTerminalCleanupDispatcher dispatcher) {
        return new SshTerminalCleanupSubmission(results, dispatcher);
    }
}
