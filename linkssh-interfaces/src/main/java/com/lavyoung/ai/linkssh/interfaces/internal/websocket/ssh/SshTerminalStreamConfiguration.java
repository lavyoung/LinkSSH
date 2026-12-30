package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.TaskScheduler;

/**
 * 依赖只在组合时装配一次，不逐次构造 TaskPolicy，也不装配独立清理任务表。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
@EnableConfigurationProperties(SshTerminalStreamProperties.class)
class SshTerminalStreamConfiguration {
    @Bean
    SshTerminalStreamRegistry sshTerminalStreamRegistry(
        @Value("${linkssh.ssh.terminal.max-terminals}") int capacity) {
        return new SshTerminalStreamRegistry(capacity);
    }

    @Bean
    SshTerminalStreamService sshTerminalStreamService(
        SshTerminalManagement terminals, CallerSessionValidity sessions, SshTerminalStreamRegistry registry,
        SshTerminalStreamProperties properties,
        @Qualifier("sshTerminalIoExecutor") AsyncTaskExecutor io,
        @Qualifier("sshTerminalCleanupExecutor") AsyncTaskExecutor cleanup,
        SshTerminalClientControlCodec clientCodec, SshTerminalServerControlCodec serverCodec,
        SshTerminalCleanupDiagnostics diagnostics) {
        return new SshTerminalStreamService(terminals, sessions, registry, properties, io, cleanup,
            clientCodec, serverCodec, diagnostics);
    }

    @Bean
    SshTerminalStreamLifecycle sshTerminalStreamLifecycle(SshTerminalStreamService streams,
                                                          @Qualifier("sshTerminalTaskScheduler") TaskScheduler scheduler) {
        return new SshTerminalStreamLifecycle(streams, scheduler);
    }
}
