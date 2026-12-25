package com.lavyoung.ai.linkssh.session;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 在本地后端就绪后监听父进程关闭指令，并请求 Spring 释放资源。
 *
 * <p>与初始化读取器共享受控输入管道，在会话初始化完成后才开始监听。
 * 输入流由组合根管理，本监听器不关闭它。</p>
 *
 * @since 0.1.0
 */
@Slf4j
@Component
@Profile("desktop-local")
final class LinkSshLocalApiShutdownListener implements ApplicationListener<ApplicationReadyEvent> {

    /**
     * 当前监听器所属的应用上下文。
     */
    private final ConfigurableApplicationContext owner;

    /**
     * 已完成初始化帧读取的父进程管道。
     */
    private final InputStream input;

    /**
     * 防止重复就绪事件创建多个管道读取者。
     */
    private final AtomicBoolean started = new AtomicBoolean();

    /**
     * 创建生产环境监听器。
     *
     * @param owner   当前应用上下文
     * @param input   由组合根管理的受控输入管道
     * @param session 已初始化会话，保证启动帧先于关闭帧读取
     * @throws NullPointerException 当任一依赖为空时抛出
     */
    @Autowired
    LinkSshLocalApiShutdownListener(ConfigurableApplicationContext owner,
                                    @Qualifier("linkSshLocalApiSessionInput") InputStream input,
                                    LinkSshLocalApiSession session) {
        this(owner, input);
        Objects.requireNonNull(session, "Local API session must not be null");
    }

    /**
     * 创建使用指定输入的监听器，供包内隔离测试使用。
     *
     * @param owner 当前应用上下文
     * @param input 受控输入流
     * @throws NullPointerException 当任一依赖为空时抛出
     */
    LinkSshLocalApiShutdownListener(ConfigurableApplicationContext owner, InputStream input) {
        this.owner = Objects.requireNonNull(owner, "Application context must not be null");
        this.input = Objects.requireNonNull(input, "Shutdown input must not be null");
    }

    /**
     * 为所属上下文启动一次关闭指令监听。
     *
     * @param event 应用启动就绪事件
     */
    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        if (event.getApplicationContext() != owner || !owner.isActive()) {
            return;
        }
        if (!started.compareAndSet(false, true)) {
            return;
        }

        Thread.ofVirtual()
            .name("linkssh-local-api-shutdown-input")
            .start(this::awaitShutdown);
    }

    /**
     * 等待关闭信号，协议或管道故障同样请求失败关闭。
     */
    private void awaitShutdown() {
        try {
            var reason = LinkSshLocalApiShutdownInput.awaitShutdown(input);
            if (owner.isActive()) {
                log.info("Local API shutdown requested: reason={}", reason);
            }
        } catch (IOException failure) {
            if (owner.isActive()) {
                log.error("Failed to read local API shutdown instruction", failure);
            }
        } finally {
            if (owner.isActive()) {
                Thread.ofPlatform().daemon(false)
                    .name("linkssh-local-api-context-close")
                    .start(this::closeOwner);
            }
        }
    }

    /**
     * 执行上下文关闭；故障保留诊断，由父进程超时回收兜底。
     */
    private void closeOwner() {
        try {
            owner.close();
        } catch (RuntimeException failure) {
            log.error("Failed to close local API application context", failure);
        }
    }
}
