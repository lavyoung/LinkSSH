package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示可信认证入口确认的当前调用者会话。
 *
 * <p>仅用于入站协议适配，不包含认证令牌，不替代主机访问授权。
 * 实例由专用 MVC 参数解析器根据已认证身份创建，
 * 不允许通过请求体、查询参数或表单字段绑定。</p>
 *
 * @param sessionId 已认证的调用者会话标识
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record CallerSession(UUID sessionId) {

    /**
     * 创建完整的调用者会话上下文。
     *
     * @throws NullPointerException 当会话标识为空时抛出
     */
    public CallerSession {
        Objects.requireNonNull(sessionId, "Caller session id must not be null");
    }

    /**
     * 避免普通对象日志输出调用者会话标识。
     *
     * @return 不包含会话标识的固定描述
     */
    @Override
    public String toString() {
        return "CallerSession[redacted]";
    }
}
