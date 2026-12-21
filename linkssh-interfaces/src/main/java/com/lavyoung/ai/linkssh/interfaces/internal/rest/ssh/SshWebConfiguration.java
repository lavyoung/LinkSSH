package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 绑定 SSH 入口等待策略，不向业务模块暴露 Spring Boot 配置类型。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SshTimeoutProperties.class)
public class SshWebConfiguration {

}
