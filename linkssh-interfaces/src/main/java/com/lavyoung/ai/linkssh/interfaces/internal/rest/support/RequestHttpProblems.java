package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.HttpProblemDefinition;
import org.springframework.http.HttpStatus;

/**
 * 集中维护本功能实际使用的错误定义；翻译来自资源，不保存请求状态或响应。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public enum RequestHttpProblems implements HttpProblemDefinition {
    /**
     * 协议错误 REQUEST.INVALID。
     */
    INVALID(HttpStatus.BAD_REQUEST, "REQUEST.INVALID"),
    /**
     * 协议错误 REQUEST.BODY_INVALID。
     */
    BODY_INVALID(HttpStatus.BAD_REQUEST, "REQUEST.BODY_INVALID"),

    /**
     * 请求正文超过允许大小。
     */
    BODY_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "REQUEST.BODY_TOO_LARGE");

    private final HttpStatus status;
    private final String code;

    RequestHttpProblems(HttpStatus status, String code) {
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
