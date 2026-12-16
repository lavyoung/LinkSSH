package com.lavyoung.ai.linkssh.execution;


import com.lavyoung.ai.linkssh.host.HostId;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * 提供 SSH 会话连接、断开和状态查询的公开应用门面。
 *
 * <p>连接时根据主机标识读取已保存的配置，凭据正文由内部端口解析。
 * 不向调用方暴露 SSH 客户端、会话或通道类型。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshSessionManagement {

    /**
     * 根据已保存的主机配置建立 SSH 会话。
     *
     * @param command 会话标识、主机标识及连接超时
     * @return 主机不存在时返回空；已尝试连接时返回成功或失败结果
     * @throws NullPointerException 当命令为 {@code null} 时抛出
     */
    Optional<SshConnectionResult> connect(ConnectCommand command);

    /**
     * 断开指定会话并释放资源。
     *
     * <p>会话不存在或已断开时允许重复调用。</p>
     *
     * @param sessionId    需要断开的会话标识
     * @param closeTimeout 等待连接关闭的最大时间
     * @throws NullPointerException     当任一参数为 {@code null} 时抛出
     * @throws IllegalArgumentException 当关闭超时为零或负数时抛出
     */
    void disconnect(SshSessionId sessionId, Duration closeTimeout);

    /**
     * 查询当前进程中已注册会话的状态。
     *
     * @param sessionId 需要查询的会话标识
     * @return 当前状态；会话未注册或已清理时返回空
     * @throws NullPointerException 当会话标识为 {@code null} 时抛出
     */
    Optional<SshSessionStatus> findStatus(SshSessionId sessionId);

    /**
     * 描述一次 SSH 连接请求。
     *
     * @param sessionId             本次连接使用的会话标识
     * @param hostId                已保存的主机配置标识
     * @param connectTimeout        建立网络连接的最大时间
     * @param authenticationTimeout 完成身份认证的最大时间
     */
    record ConnectCommand(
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
