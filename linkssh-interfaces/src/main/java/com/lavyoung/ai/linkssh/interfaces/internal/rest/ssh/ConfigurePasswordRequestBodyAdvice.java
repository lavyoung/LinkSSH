package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConfigurePasswordRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.server.ContentTooLargeException;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.util.Arrays;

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
     * 密码配置请求的正文上限，单位为字节。
     */
    private static final int MAX_BODY_BYTES = 64 * 1024;

    /**
     * 当前请求中密码对象的清理回调名。
     */
    private static final String CLEANUP_CALLBACK = ConfigurePasswordRequestBodyAdvice.class.getName();

    /**
     * 当前请求中原始正文缓冲区的清理回调名。
     */
    private static final String BODY_CLEANUP_CALLBACK = CLEANUP_CALLBACK + ".body";

    @Override
    public boolean supports(MethodParameter methodParameter, Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return methodParameter.getParameterType() == ConfigurePasswordRequest.class;
    }

    /**
     * 在 JSON 解析前限制实际正文大小，并管理自有缓冲区。
     *
     * @param inputMessage  原始 HTTP 输入
     * @param parameter     当前 Controller 参数
     * @param targetType    反序列化目标类型
     * @param converterType 实际消息转换器
     * @return 保留请求头、提供有界正文的 HTTP 输入
     * @throws IOException              正文读取失败时保留原因传播
     * @throws ContentTooLargeException 实际正文超过上限时抛出
     */
    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage inputMessage, MethodParameter parameter, Type targetType, Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        byte[] buffer = new byte[MAX_BODY_BYTES + 1];
        boolean registered = false;
        try {
            int size = inputMessage.getBody().readNBytes(buffer, 0, buffer.length);
            if (size > MAX_BODY_BYTES) {
                throw new ContentTooLargeException(null);
            }

            InputStream body = new ByteArrayInputStream(buffer, 0, size);
            HttpInputMessage bounded = new HttpInputMessage() {

                @Override
                public HttpHeaders getHeaders() {
                    return inputMessage.getHeaders();
                }

                @Override
                public InputStream getBody() throws IOException {
                    return body;
                }
            };

            RequestContextHolder.currentRequestAttributes()
                .registerDestructionCallback(BODY_CLEANUP_CALLBACK,
                    () -> Arrays.fill(buffer, (byte) 0), RequestAttributes.SCOPE_REQUEST);

            registered = true;
            return bounded;
        } finally {
            if (!registered) {
                Arrays.fill(buffer, (byte) 0);
            }
        }
    }

    /**
     * 在正文解析完成后，将关闭操作绑定到当前请求结束。
     */
    @Override
    public Object afterBodyRead(Object body, HttpInputMessage inputMessage, MethodParameter parameter, Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        if (body == null) {
            return null;
        }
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
