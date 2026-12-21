package com.lavyoung.ai.linkssh.configuration;

import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;

import java.util.List;
import java.util.Set;

/**
 * 注册本地 API 来源、跨域与认证过滤器。
 *
 * <p>仅声明注册对象，不再声明独立 Filter Bean，避免重复注册。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("local-windows")
public class LinkSshLocalApiHttpConfiguration {

    /**
     * 为本地 HTTP 请求注册统一保护入口。
     *
     * @param session        已完成受控初始化的本地会话
     * @param httpProblems   MVC 与过滤器共用的本地化问题响应门面
     * @param allowedOrigins 部署明确允许的 Origin 列表
     * @return 单次注册的本地 API 过滤器
     * @throws NullPointerException     当必需依赖为空时抛出
     * @throws IllegalArgumentException 当 Origin 配置无效时抛出
     */
    @Bean
    FilterRegistrationBean<LinkSshLocalApiFilter> linkSshLocalApiFilterFilterRegistration(
        LinkSshLocalApiSession session,
        HttpProblems httpProblems,
        @Value("${linkssh.local-api.allowed-origins}") List<String> allowedOrigins
    ) {
        LinkSshLocalApiFilter filter = new LinkSshLocalApiFilter(session, Set.copyOf(allowedOrigins), httpProblems);

        FilterRegistrationBean<LinkSshLocalApiFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setName("linkSshLocalApiFilter");
        registration.addUrlPatterns("/*");
        registration.setDispatcherTypes(DispatcherType.REQUEST);
        registration.setAsyncSupported(true);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);

        return registration;
    }
}
