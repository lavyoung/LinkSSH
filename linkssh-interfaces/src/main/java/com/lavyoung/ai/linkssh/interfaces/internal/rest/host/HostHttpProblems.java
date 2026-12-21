package com.lavyoung.ai.linkssh.interfaces.internal.rest.host;

import com.lavyoung.ai.linkssh.interfaces.HttpProblemDefinition;
import org.springframework.http.HttpStatus;

/**
 * 集中维护本功能实际使用的错误定义；翻译来自资源，不保存请求状态或响应。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public enum HostHttpProblems implements HttpProblemDefinition {
    /**
     * 协议错误 HOST.NOT_FOUND。
     */
    NOT_FOUND(HttpStatus.NOT_FOUND, "HOST.NOT_FOUND");

    private final HttpStatus status;
    private final String code;

    HostHttpProblems(HttpStatus status, String code) {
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
