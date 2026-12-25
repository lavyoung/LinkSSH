package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * 在本地部署中注册调用者会话参数解析器。
 *
 * <p>通过 WebMvcConfigurer 扩展既有 MVC 配置，不增加 EnableWebMvc，
 * 不接管 Spring Boot 的 MVC 自动配置，不影响远程模式的身份适配。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
public class LocalCallerSessionWebConfiguration implements WebMvcConfigurer {

    /**
     * 为声明 CallerSession 的入站方法注册无状态解析器。
     *
     * @param resolvers Spring 提供的自定义解析器列表
     */
    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new LocalCallerSessionArgumentResolver());
    }
}
