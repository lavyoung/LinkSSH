package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConfigurePasswordRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.lang.reflect.Type;

/**
 * 为已成功反序列化的密码请求注册请求结束清理。
 *
 * <p>在 Controller 参数校验和调用之前注册，后续处理失败也能关闭请求对象。
 * 仅用于同步密码录入，不允许异步任务捕获该请求或延长其秘密生命周期。</p>
 *
 * <p>不负责 JSON 解析，不保证 Jackson 未交付的中间数组已清零。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@ControllerAdvice(
    basePackages = "com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh"
)
public class ConfigurePasswordRequestBodyAdvice extends RequestBodyAdviceAdapter {

    /**
     * 当前 HTTP 请求内唯一密码正文的清理回调名，不保存请求状态。
     */
    private static final String CLEANUP_CALLBACK = ConfigurePasswordRequestBodyAdvice.class.getName();

    @Override
    public boolean supports(MethodParameter methodParameter, Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return methodParameter.getParameterType() == ConfigurePasswordRequest.class;
    }

    /**
     * 在正文解析完成后，将关闭操作绑定到当前请求结束。
     */
    @Override
    public Object afterBodyRead(Object body, HttpInputMessage inputMessage, MethodParameter parameter, Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        ConfigurePasswordRequest request = (ConfigurePasswordRequest) body;
        try {
            RequestContextHolder.currentRequestAttributes()
                .registerDestructionCallback(CLEANUP_CALLBACK, request::close, RequestAttributes.SCOPE_REQUEST);
            return request;
        } catch (RuntimeException e) {
            request.close();
            throw e;
        }
    }
}
