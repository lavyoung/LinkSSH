package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.internal.protocol.UuidText;
import org.jspecify.annotations.Nullable;

import java.security.Principal;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 表示可信认证入口确认的当前调用者会话。
 *
 * <p>仅用于入站协议适配，不包含认证令牌，不替代主机访问授权。
 * 本地协议入口共用 fromLocalPrincipal 适配已认证的 UUID 身份，
 * 不允许通过请求体、查询参数或表单字段绑定。</p>
 *
 * @param sessionId 已认证的调用者会话标识
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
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
     * 将本地认证入口提供的 Principal 适配为调用者会话。
     *
     * <p>只适用于本地 UUID 身份约定，不执行认证或有效性检查。
     * 身份缺失或格式非法返回空；不读取客户端身份字段，不延长会话。
     * Principal 读取发生技术故障时保留原始异常传播。</p>
     *
     * @param principal 可信认证入口提供的身份，允许缺失
     * @return 已解析会话，身份缺失或格式非法时为空
     * @throws RuntimeException 读取 Principal 发生技术故障
     */
    public static Optional<CallerSession> fromLocalPrincipal(@Nullable Principal principal) {
        if (principal == null) {
            return Optional.empty();
        }

        String name = principal.getName();
        if (name == null) {
            return Optional.empty();
        }

        try {
            return Optional.of(new CallerSession(UuidText.parseCanonical(name)));
        } catch (IllegalArgumentException invalidIdentity) {
            return Optional.empty();
        }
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
