package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ContentTooLargeException;

/**
 * 仅映射预期的请求格式错误，不回显 rejectedValue，不吞掉内部运行时异常。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@RestControllerAdvice(basePackages = "com.lavyoung.ai.linkssh.interfaces.internal.rest")
@RequiredArgsConstructor
public class RequestProblemAdvice {
    private final HttpProblems httpProblems;

    /**
     * @return 不包含原始请求正文的固定问题响应
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> unreadableBody() {
        return httpProblems.response(RequestHttpProblems.BODY_INVALID);
    }

    /**
     * @return 不包含错误参数值的固定问题响应
     */
    @ExceptionHandler({MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> invalidRequest() {
        return httpProblems.response(RequestHttpProblems.INVALID);
    }

    /**
     * 返回正文超限的统一问题响应。
     *
     * @return HTTP 413、稳定错误码和本地化文案
     */
    @ExceptionHandler(ContentTooLargeException.class)
    public ResponseEntity<ProblemDetail> bodyTooLarge() {
        return httpProblems.response(RequestHttpProblems.BODY_TOO_LARGE);
    }
}
