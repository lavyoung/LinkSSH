package com.lavyoung.ai.linkssh.interfaces;

import java.util.UUID;

/**
 * 检查可信认证入口提供的调用者会话是否仍然有效。
 *
 * <p>供长连接和后台流任务重新检查会话有效性。
 * 实现负责查询认证会话的有效期、关闭或撤销状态，
 * 不向调用方暴露令牌、令牌摘要或认证存储细节。</p>
 *
 * <p>本契约不执行首次认证，也不替代主机访问授权。
 * 调用者会话标识必须来自可信认证结果，
 * 不得直接使用请求正文或查询参数中的身份字段。</p>
 *
 * <p>实现必须支持并发调用，不因检查而延长会话有效期。
 * 返回值仅表示检查时刻的状态，不保证后续操作期间始终有效，
 * 也不能撤回已经提交给 SSH 通道的字节。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@FunctionalInterface
public interface CallerSessionValidity {

    /**
     * 判断指定调用者会话在当前检查时刻是否有效。
     *
     * <p>会话不存在、已过期、已关闭或已撤销时返回 false。
     * 检查发生技术故障时保留原始原因并传播异常，
     * 不得将无法确认的状态视为有效。</p>
     *
     * @param callerSessionId 可信认证结果中的调用者会话标识，
     *                        不是用户标识，也不是认证凭证
     * @return 会话存在且当前有效时返回 true，否则返回 false
     * @throws NullPointerException 当会话标识为 null 时抛出
     * @throws RuntimeException     当无法完成有效性检查时传播
     */
    boolean isActive(UUID callerSessionId);
}
