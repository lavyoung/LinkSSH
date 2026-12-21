package com.lavyoung.ai.linkssh.interfaces;

import org.springframework.http.HttpStatus;

/**
 * 集中维护本功能实际使用的错误定义；翻译来自资源，不保存请求状态或响应。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public enum LocalApiHttpProblems implements HttpProblemDefinition {
    /**
     * 协议错误 LOCAL_API.UNAUTHORIZED。
     */
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "LOCAL_API.UNAUTHORIZED"),
    /**
     * 协议错误 LOCAL_API.REQUEST_REJECTED。
     */
    REQUEST_REJECTED(HttpStatus.FORBIDDEN, "LOCAL_API.REQUEST_REJECTED");

    private final HttpStatus status;
    private final String code;

    LocalApiHttpProblems(HttpStatus status, String code) {
        this.status = status;
        this.code = code;
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String code() {
        return code;
    }
}
