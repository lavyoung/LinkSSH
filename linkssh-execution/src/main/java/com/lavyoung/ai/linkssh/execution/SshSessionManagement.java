package com.lavyoung.ai.linkssh.execution;


import com.lavyoung.ai.linkssh.host.HostId;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 提供绑定可信调用者的 SSH 会话生命周期管理。
 *
 * <p>调用者身份由认证入口提供，不从客户端业务字段读取。
 * 不向调用方暴露底层 SSH 客户端或会话类型。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshSessionManagement {

    /**
     * 根据已保存的主机配置建立当前调用者的 SSH 会话。
     *
     * @param command 可信调用者、连接标识、主机及超时
     * @return 主机不存在时为空；其他情况返回连接、待配置或占位拒绝结果
     * @throws NullPointerException 当命令为空时抛出
     */
    Optional<SshConnectionResult> connect(ConnectCommand command);

    /**
     * 关闭当前调用者拥有的连接。
     *
     * <p>连接不存在或属于其他调用者时不执行操作，不透露归属信息。
     * 底层资源关闭失败时保留归属并传播异常。</p>
     *
     * @param callerSessionId 认证入口提供的调用者会话标识
     * @param sessionId       待关闭的 SSH 连接标识
     * @param closeTimeout    底层关闭操作的等待预算，不包含单连接锁等待
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当关闭预算不是正数时抛出
     */
    void disconnect(UUID callerSessionId, SshSessionId sessionId, Duration closeTimeout);

    /**
     * 查询当前调用者拥有的连接状态。
     *
     * <p>不存在、归属不符或已完成终态清理时统一返回空。</p>
     *
     * @param callerSessionId 认证入口提供的调用者会话标识
     * @param sessionId       待查询的 SSH 连接标识
     * @return 当前连接状态；不可访问或已清理时为空
     * @throws NullPointerException 当任一参数为空时抛出
     */
    Optional<SshSessionStatus> findStatus(UUID callerSessionId, SshSessionId sessionId);

    /**
     * 描述一次绑定可信调用者的连接请求。
     *
     * @param callerSessionId       认证入口提供的调用者身份
     * @param sessionId             后端生成的本次连接标识
     * @param hostId                已保存的主机配置标识
     * @param connectTimeout        建立网络连接的等待预算
     * @param authenticationTimeout 完成认证的等待预算
     */
    record ConnectCommand(
        UUID callerSessionId,
        SshSessionId sessionId,
        HostId hostId,
        Duration connectTimeout,
        Duration authenticationTimeout
    ) {

        /**
         * 创建参数完整且超时为正数的连接命令。
         *
         * @throws NullPointerException     当任一参数为 {@code null} 时抛出
         * @throws IllegalArgumentException 当任一超时为零或负数时抛出
         */
        public ConnectCommand {
            Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
            Objects.requireNonNull(sessionId, "SSH session id must not be null");
            Objects.requireNonNull(hostId, "Host id must not be null");
            Objects.requireNonNull(connectTimeout, "Connect timeout must not be null");
            Objects.requireNonNull(authenticationTimeout, "Authentication timeout must not be null");

            if (connectTimeout.isZero() || connectTimeout.isNegative()) {
                throw new IllegalArgumentException("Connect timeout must be positive");
            }

            if (authenticationTimeout.isZero() || authenticationTimeout.isNegative()) {
                throw new IllegalArgumentException("Authentication timeout must be positive");
            }
        }
    }
}
