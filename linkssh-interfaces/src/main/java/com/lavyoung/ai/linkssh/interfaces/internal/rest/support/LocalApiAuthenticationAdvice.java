package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.LocalApiHttpProblems;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 将本地调用者身份缺失转换为统一的认证拒绝响应。
 *
 * <p>仅处理参数解析器的专用拒绝，不捕获存储、SSH 或未知运行时异常。
 * 前置过滤器的拒绝不经过本处理器。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@RestControllerAdvice(basePackages = "com.lavyoung.ai.linkssh.interfaces.internal.rest")
@Profile("desktop-local")
@RequiredArgsConstructor
public class LocalApiAuthenticationAdvice {
    private final HttpProblems httpProblems;

    /**
     * 返回固定安全文案及 Bearer 认证挑战。
     *
     * @return HTTP 401 和稳定的本地认证错误码
     */
    @ExceptionHandler(LocalCallerSessionArgumentResolver.SessionRequiredException.class)
    public ResponseEntity<ProblemDetail> sessionRequired() {
        ProblemDetail problem = httpProblems.create(LocalApiHttpProblems.UNAUTHORIZED);
        return httpProblems.responseBuilder(problem)
            .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
            .build();
    }
}
