package com.lavyoung.ai.linkssh.testsupport;

import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.ProblemHttpConfiguration;

/**
 * 复用生产配置构造独立协议测试门面，不创建第二套测试翻译或序列化规则。
 */
public final class HttpProblemTestSupport {
    private HttpProblemTestSupport() {
    }

    /**
     * @return 使用真实资源和 Spring 转换器的无请求状态门面
     */
    public static HttpProblems httpProblems() {
        var configuration = new ProblemHttpConfiguration();
        return configuration.httpProblems(configuration.i18n(configuration.messageSource(), configuration.localeResolver()),
            new org.springframework.beans.factory.support.DefaultListableBeanFactory()
                .getBeanProvider(org.springframework.http.converter.json.JacksonJsonHttpMessageConverter.class));
    }
}
