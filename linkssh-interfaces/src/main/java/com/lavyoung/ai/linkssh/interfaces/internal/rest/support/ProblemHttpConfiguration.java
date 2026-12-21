package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

import java.util.List;
import java.util.Locale;

/**
 * 配置统一语言资源、Servlet/MVC 协商和响应门面；不接管 MVC 自动配置。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
public class ProblemHttpConfiguration {
    /**
     * @return 当前 HTTP 最终失败边界的诊断记录器
     */
    @Bean
    DiagnosticRecorder diagnosticRecorder() {
        return new DiagnosticRecorder();
    }

    /**
     * @return UTF-8 资源，禁用操作系统语言回退
     */
    @Bean
    public MessageSource messageSource() {
        var source = new ResourceBundleMessageSource();
        source.setBasename("i18n/problems");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    /**
     * @return 支持中文、英文语言族并规范化为固定语言标签的解析器
     */
    @Bean
    public LocaleResolver localeResolver() {
        var resolver = new AcceptHeaderLocaleResolver() {
            @Override
            public Locale resolveLocale(HttpServletRequest request) {
                return I18n.normalize(super.resolveLocale(request));
            }
        };
        resolver.setSupportedLocales(List.of(Locale.SIMPLIFIED_CHINESE, Locale.CHINESE, Locale.US, Locale.ENGLISH));
        resolver.setDefaultLocale(Locale.SIMPLIFIED_CHINESE);
        return resolver;
    }

    /**
     * 装配统一文案解析组件。
     *
     * @param messageSource  共享资源
     * @param localeResolver 共享请求语言策略
     * @return 无状态 I18n
     */
    @Bean
    public I18n i18n(MessageSource messageSource, LocaleResolver localeResolver) {
        return new I18n(messageSource, localeResolver);
    }

    /**
     * 优先复用部署提供的 Spring JSON 转换器；轻量容器使用相同的标准转换器。
     *
     * @param i18n       统一资源策略
     * @param converters 部署配置的 JSON 转换器
     * @return 同时用于 MVC 工厂和过滤器的门面
     */
    @Bean
    public HttpProblems httpProblems(I18n i18n, ObjectProvider<JacksonJsonHttpMessageConverter> converters) {
        return new DefaultHttpProblems(i18n, converters.getIfAvailable(JacksonJsonHttpMessageConverter::new));
    }
}
