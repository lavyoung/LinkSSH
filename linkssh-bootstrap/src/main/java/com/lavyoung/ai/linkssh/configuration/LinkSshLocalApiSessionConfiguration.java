package com.lavyoung.ai.linkssh.configuration;

import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;

/**
 * 装配本地 API 会话的受控启动输入与关闭生命周期。
 *
 * <p>初始化失败时终止启动，不回退到匿名会话。
 * 该配置只负责初始化资源，HTTP 认证和来源校验由后续适配器完成。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
public class LinkSshLocalApiSessionConfiguration {

    /**
     * 本地会话有效期，普通请求不会续期。
     */
    private static final Duration SESSION_LIFETIME = Duration.ofMinutes(30);

    /**
     * 启动阶段等待初始化帧的最长时间。
     */
    private static final Duration INPUT_TIMEOUT = Duration.ofSeconds(10);

    /**
     * 将启动端提供的标准输入交给 Spring 管理。
     *
     * <p>标准输入应由可信启动端重定向为专用管道，
     * 不通过交互终端手动输入令牌。</p>
     *
     * @return 当前进程的受控标准输入
     * @throws IllegalStateException 当进程连接到交互控制台时抛出
     */
    @Bean(destroyMethod = "close")
    @Lazy(false)
    InputStream linkSshLocalApiSessionInput() {
        if (System.console() != null) {
            throw new IllegalStateException("Local API session requires redirected startup input");
        }
        return System.in;
    }

    /**
     * 在容器初始化阶段读取令牌并创建本地 API 会话。
     *
     * <p>会话依赖输入流，因此容器销毁时先关闭会话，
     * 再关闭输入流。读取失败时由 Spring 清理已创建的资源。</p>
     *
     * @param input 启动端提供、由 Spring 管理的输入流
     * @return 已初始化的本地会话
     * @throws IOException          当初始化帧错误、截断或等待超时时抛出
     * @throws InterruptedException 当初始化等待被中断时恢复标记并传播
     */
    @Bean(destroyMethod = "close")
    @Lazy(false)
    LinkSshLocalApiSession linkSshLocalApiSession(@Qualifier("linkSshLocalApiSessionInput") InputStream input) throws IOException, InterruptedException {
        try {
            return LinkSshLocalApiSessionInput.readWithin(input, SESSION_LIFETIME, Clock.systemUTC(), INPUT_TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }
}
