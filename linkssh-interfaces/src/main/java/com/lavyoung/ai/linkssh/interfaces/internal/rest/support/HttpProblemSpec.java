package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import org.springframework.http.HttpStatus;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 定义可复用、不可变的 HTTP 问题描述。
 *
 * <p>仅保存协议状态、稳定错误码及受控文案。
 * 不保存请求信息、异常、凭据或可变的 ProblemDetail。</p>
 *
 * @param status 对应的 HTTP 错误状态
 * @param code 稳定错误码
 * @param title 简短的问题标题
 * @param detail 可公开的固定说明
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record HttpProblemSpec(HttpStatus status, String code, String title, String detail) {

    private static final int MAX_CODE_LENGTH = 128;

    private static final Pattern CODE_PATTERN =
        Pattern.compile("[A-Z][A-Z0-9_]*(?:\\.[A-Z][A-Z0-9_]*)+");

    /**
     * 创建完整、有效的问题定义。
     *
     * @throws NullPointerException 当任一参数为空时抛出
     * @throws IllegalArgumentException 当状态、错误码或文案非法时抛出
     */
    public HttpProblemSpec {
        validateContent(status, title, detail);
        Objects.requireNonNull(code, "Problem code must not be null");

        if (code.length() > MAX_CODE_LENGTH || !CODE_PATTERN.matcher(code).matches()) {
            throw new IllegalArgumentException(
                "Problem code must use DOMAIN.CODE format and at most 128 characters"
            );
        }
    }

    /**
     * 为本包的问题构造入口统一校验状态及文案。
     *
     * @param status 对应的 HTTP 状态
     * @param title 问题标题
     * @param detail 固定问题说明
     * @throws NullPointerException 当任一参数为空时抛出
     * @throws IllegalArgumentException 当状态不是错误或文案为空白时抛出
     */
    static void validateContent(HttpStatus status, String title, String detail) {
        Objects.requireNonNull(status, "Problem status must not be null");
        Objects.requireNonNull(title, "Problem title must not be null");
        Objects.requireNonNull(detail, "Problem detail must not be null");

        if (!status.isError()) {
            throw new IllegalArgumentException("Problem status must be 4xx or 5xx");
        }
        if (title.isBlank() || detail.isBlank()) {
            throw new IllegalArgumentException("Problem title and detail must not be blank");
        }
    }
}
