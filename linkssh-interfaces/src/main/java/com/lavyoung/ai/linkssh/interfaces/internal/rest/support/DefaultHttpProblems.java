package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.HttpProblemDefinition;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

/**
 * 统一响应实现；MVC 和过滤器复用正文构造以及 Spring 的 ProblemDetail JSON 转换器。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class DefaultHttpProblems implements HttpProblems {
    private final I18n i18n;
    private final JacksonJsonHttpMessageConverter converter;

    /**
     * 创建共享响应组件，不保存请求或当前语言。
     *
     * @param i18n      统一资源解析器
     * @param converter 共享配置的 Spring JSON 转换器
     */
    public DefaultHttpProblems(I18n i18n, JacksonJsonHttpMessageConverter converter) {
        this.i18n = Objects.requireNonNull(i18n);
        this.converter = Objects.requireNonNull(converter);
    }

    @Override
    public ResponseEntity<ProblemDetail> response(HttpProblemDefinition definition) {
        return responseBuilder(create(definition)).build();
    }

    @Override
    public ProblemDetail create(HttpProblemDefinition definition) {
        return create(definition, i18n.locale());
    }

    private ProblemDetail create(HttpProblemDefinition definition, Locale locale) {
        Objects.requireNonNull(definition, "Problem definition must not be null");
        var spec = new HttpProblemSpec(definition.status(), definition.code(),
            i18n.text(definition.titleKey(), true, locale), i18n.text(definition.detailKey(), false, locale));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(spec.status(), spec.detail());
        problem.setTitle(spec.title());
        problem.setProperty("code", spec.code());
        return problem;
    }

    @Override
    public ResponseEntity.HeadersBuilder<?> responseBuilder(ProblemDetail problem) {
        Objects.requireNonNull(problem, "Problem body must not be null");
        if (problem.getStatus() < 400 || problem.getStatus() > 599) {
            throw new IllegalArgumentException("Problem status must be 4xx or 5xx");
        }
        return ResponseEntity.of(problem).header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
            .header(HttpHeaders.CONTENT_LANGUAGE, i18n.locale().toLanguageTag()).varyBy(HttpHeaders.ACCEPT_LANGUAGE);
    }

    @Override
    public void write(HttpProblemDefinition definition, HttpServletRequest request,
                      HttpServletResponse response) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        Locale locale = i18n.locale(request);
        ProblemDetail body = create(definition, locale);
        response.setStatus(body.getStatus());
        response.setCharacterEncoding("UTF-8");
        response.setHeader(HttpHeaders.CONTENT_LANGUAGE, locale.toLanguageTag());
        boolean varies = response.getHeaders(HttpHeaders.VARY).stream()
            .flatMap(value -> Arrays.stream(value.split(",")))
            .anyMatch(value -> value.trim().equals("*") || value.trim().equalsIgnoreCase(HttpHeaders.ACCEPT_LANGUAGE));
        if (!varies) {
            response.addHeader(HttpHeaders.VARY, HttpHeaders.ACCEPT_LANGUAGE);
        }
        converter.write(body, MediaType.APPLICATION_PROBLEM_JSON, new ServletServerHttpResponse(response));
    }
}
