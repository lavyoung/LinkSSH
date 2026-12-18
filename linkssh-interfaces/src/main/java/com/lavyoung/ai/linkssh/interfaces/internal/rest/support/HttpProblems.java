package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import org.springframework.http.*;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 统一创建 REST 问题正文及对应的 HTTP 响应构造器。
 *
 * <p>只负责协议结构，不决定业务错误分类、认证方式或缓存策略。
 * 标题和详情必须来自受控文案，不能传入底层异常消息或请求正文。
 * 每次调用创建独立正文，不保存可变请求状态。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class HttpProblems {

    private static final int MAX_CODE_LENGTH = 128;

    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Z][A-Z0-9_]*(?:\\.[A-Z][A-Z0-9_]*)+");

    private HttpProblems() {
    }

    /**
     * 创建错误正文，由具体接口补充安全的结果字段。
     *
     * @param status 错误对应的 HTTP 状态，只允许 4xx 或 5xx
     * @param title  简短、受控的问题标题
     * @param detail 可公开的固定问题说明
     * @return 本次调用独立的问题正文
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当状态不是错误或文案为空白时抛出
     */
    public static ProblemDetail create(HttpStatus status, String title, String detail) {
        Objects.requireNonNull(status, "Problem status must not be null");
        Objects.requireNonNull(title, "Problem title must not be null");
        Objects.requireNonNull(detail, "Problem detail must not be null");

        if (!status.isError()) {
            throw new IllegalArgumentException("Problem status must be 4xx or 5xx");
        }
        if (title.isBlank() || detail.isBlank()) {
            throw new IllegalArgumentException("Problem title and detail must not be blank");
        }

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }

    /**
     * 创建包含稳定错误码的问题正文。
     *
     * @param status 错误对应的 HTTP 状态，只允许 4xx 或 5xx
     * @param title  简短、受控的问题标题
     * @param detail 可公开的固定问题说明
     * @param code   代码中定义的错误码，采用 DOMAIN.CODE 格式，最多 128 个字符
     * @return 带有 code 扩展字段的独立问题正文
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当状态、文案或错误码格式非法时抛出
     */
    public static ProblemDetail create(
        HttpStatus status, String title, String detail, String code) {
        Objects.requireNonNull(code, "Problem code must not be null");
        if (code.length() > MAX_CODE_LENGTH || !CODE_PATTERN.matcher(code).matches()) {
            throw new IllegalArgumentException("Problem code must use DOMAIN.CODE format and at most 128 characters");
        }

        ProblemDetail problem = create(status, title, detail);
        problem.setProperty("code", code);
        return problem;
    }

    /**
     * 创建已绑定正文、状态和问题媒体类型的响应构造器。
     *
     * <p>调用方可以补充明确需要的安全响应头，然后调用 build() 完成响应。
     * 不在这里统一指定认证挑战或缓存策略；不得在创建构造器后修改正文状态。</p>
     *
     * @param problem 已完成安全字段填充的问题正文
     * @return 绑定了问题正文的响应构造器
     * @throws NullPointerException     当问题正文为空时抛出
     * @throws IllegalArgumentException 当正文状态不是 4xx 或 5xx 时抛出
     */
    public static ResponseEntity.HeadersBuilder<?> responseBuilder(ProblemDetail problem) {
        Objects.requireNonNull(problem, "Problem body must not be null");
        if (problem.getStatus() < 400 || problem.getStatus() > 599) {
            throw new IllegalArgumentException("Problem status must be 4xx or 5xx");
        }

        return ResponseEntity.of(problem)
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    }

}
