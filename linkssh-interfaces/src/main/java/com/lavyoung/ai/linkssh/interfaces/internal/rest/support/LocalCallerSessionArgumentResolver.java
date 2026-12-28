package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.internal.protocol.UuidText;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.io.Serial;
import java.security.Principal;
import java.util.UUID;

/**
 * 将本地认证入口提供的 Principal 转换为当前调用者会话。
 *
 * <p>只适配本地 UUID 身份约定，不验证令牌，也不读取客户端身份字段。
 * 实例无请求状态，可由多个请求共享。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 * @since 0.1.0
 */
public class LocalCallerSessionArgumentResolver implements HandlerMethodArgumentResolver {

    /**
     * 仅处理显式声明为 CallerSession 的方法参数。
     *
     * @param parameter Controller 方法参数
     * @return 参数类型匹配时返回 true
     */
    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType() == CallerSession.class;
    }

    /**
     * 从可信认证入口提供的身份创建调用者会话。
     *
     * @param parameter     已匹配的方法参数
     * @param container     当前 MVC 模型容器，本解析器不使用
     * @param request       当前请求，只读取其 Principal
     * @param binderFactory 数据绑定工厂，本解析器不进行请求字段绑定
     * @return 当前请求的已认证会话上下文
     * @throws SessionRequiredException 身份缺失或不是完整 UUID
     */
    @Override
    public @Nullable Object resolveArgument(MethodParameter parameter, @Nullable ModelAndViewContainer container, NativeWebRequest request, @Nullable WebDataBinderFactory binderFactory) {
        Principal principal = request.getUserPrincipal();
        if (principal == null) {
            throw new SessionRequiredException();
        }

        String name = principal.getName();
        if (name == null) {
            throw new SessionRequiredException();
        }

        UUID sessionId;
        try {
            sessionId = UuidText.parseCanonical(name);
        } catch (IllegalArgumentException failure) {
            throw new SessionRequiredException();
        }

        return new CallerSession(sessionId);
    }

    /**
     * 表达当前请求缺少合法认证身份。
     *
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    public static final class SessionRequiredException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * 创建不包含输入内容的认证拒绝。
         */
        public SessionRequiredException() {
            super("An authenticated local API session is required.");
        }
    }
}
