package com.lavyoung.ai.linkssh.session;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.*;
import java.util.Objects;

/**
 * 在本地后端启动就绪后，通过受控标准输出发布实际端口。
 *
 * <p>只处理所属上下文的就绪事件，每个实例最多尝试发送一次。
 * 通知不包含令牌或凭据，也不代表后端随后持续存活。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Component
@Profile("local-windows")
final class LinkSshLocalApiReadySignal implements ApplicationListener<ApplicationReadyEvent> {

    /**
     * 四字节 ASCII 标识 LSRD。
     */
    private static final int MAGIC = 0x4C535244;

    /**
     * 当前就绪协议版本。
     */
    private static final int VERSION = 1;

    /**
     * 当前组件所属的应用上下文。
     */
    private final ConfigurableApplicationContext owner;

    /**
     * 由进程持有的机器协议输出，不由本组件关闭。
     */
    private final OutputStream output;

    /**
     * 是否已尝试发布，防止重复事件或部分写入后重发。
     */
    private boolean publicationAttempted;

    /**
     * 创建生产环境的就绪通知组件。
     *
     * @param session 已完成受控初始化的本地会话
     * @param owner   当前组件所属上下文
     */
    @Autowired
    LinkSshLocalApiReadySignal(LinkSshLocalApiSession session, ConfigurableApplicationContext owner) {
        this(session, owner, new FileOutputStream(FileDescriptor.out));
    }

    /**
     * 创建具有指定输出通道的通知组件，供包内测试使用。
     *
     * @param session 已初始化的本地会话，确保初始化依赖成立
     * @param owner   当前组件所属上下文
     * @param output  就绪协议输出通道
     * @throws NullPointerException 当任一依赖为空时抛出
     */
    LinkSshLocalApiReadySignal(LinkSshLocalApiSession session, ConfigurableApplicationContext owner, OutputStream output) {
        Objects.requireNonNull(session, "Local API session must not be null");
        this.owner = Objects.requireNonNull(owner, "Application context must not be null");
        this.output = Objects.requireNonNull(output, "Ready output must not be null");
    }

    /**
     * 为所属上下文发布一次实际监听端口。
     *
     * @param event 应用启动就绪事件
     * @throws IllegalStateException 当上下文、监听配置或端口不满足要求时抛出
     * @throws UncheckedIOException  当协议写入失败时保留原始原因并终止启动
     */
    @Override
    public synchronized void onApplicationEvent(ApplicationReadyEvent event) {
        // 发布过
        if (event.getApplicationContext() != owner || publicationAttempted) {
            return;
        }
        if (!(owner instanceof ServletWebServerApplicationContext context)) {
            throw new IllegalStateException("Local API requires a servlet web context");
        }
        if (!"127.0.0.1".equals(owner.getEnvironment().getProperty("server.address"))) {
            throw new IllegalStateException("Local API requires IPv4 loopback configuration");
        }
        WebServer server = context.getWebServer();
        if (server == null) {
            throw new IllegalStateException("Local API web server is unavailable");
        }
        int port = server.getPort();
        if (port < 1 || port > 65535) {
            throw new IllegalStateException("Local API listening port is invalid");
        }
        publicationAttempted = true;
        try {
            DataOutputStream frame = new DataOutputStream(output);
            frame.writeInt(MAGIC);
            frame.writeByte(VERSION);
            frame.writeShort(port);
            frame.flush();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to publish local API readiness", e);
        }
    }
}
