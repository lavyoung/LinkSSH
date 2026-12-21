package com.lavyoung.ai.linkssh.interfaces;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

import java.io.IOException;

/**
 * 统一问题响应门面；MVC 和前置过滤器共享实现，不暴露内部翻译及序列化组件。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface HttpProblems {
    /**
     * 创建当前请求语言的完整问题响应。
     *
     * @param definition 稳定问题定义
     * @return 本请求语言的独立完整响应
     */
    ResponseEntity<ProblemDetail> response(HttpProblemDefinition definition);

    /**
     * 创建正文，供调用方补充用例允许的安全扩展字段。
     *
     * @param definition 稳定问题定义
     * @return 可补充安全扩展字段的独立正文
     */
    ProblemDetail create(HttpProblemDefinition definition);

    /**
     * 为已填充安全字段的正文补齐协议响应头；须在同一请求语言上下文内调用。
     *
     * @param problem 已完成安全字段填充的正文
     * @return 绑定状态、正文及语言头的构造器
     * @throws IllegalArgumentException 正文状态不属于 4xx/5xx 时抛出
     */
    ResponseEntity.HeadersBuilder<?> responseBuilder(ProblemDetail problem);

    /**
     * 在 MVC 前写同一格式的问题响应，响应已提交时不重复写入。
     *
     * @param definition 稳定问题定义
     * @param request    当前 Servlet 请求，显式用于语言协商
     * @param response   所属 Servlet 响应
     * @throws IOException 写出失败时保留 I/O 原因传播，不重试请求
     */
    void write(HttpProblemDefinition definition, HttpServletRequest request, HttpServletResponse response) throws IOException;
}
