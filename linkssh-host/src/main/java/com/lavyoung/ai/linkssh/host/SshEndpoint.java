package com.lavyoung.ai.linkssh.host;

import java.util.Objects;

/**
 * 描述 SSH 连接的地址与登录用户。
 *
 * <p>该值对象只表达连接到哪里、使用哪个用户名，不代表已经配置凭据、
 * 已经信任服务器或已经建立连接。</p>
 *
 * @param hostname 主机名、IPv4 地址或 IPv6 地址
 * @param port     SSH 服务端口
 * @param username SSH 登录用户名
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record SshEndpoint(
    String hostname,
    int port,
    String username
) {

    /**
     * 创建并规范化 SSH 地址信息。
     *
     * <p>仅执行本地参数校验，不解析域名、不访问网络，也不验证登录用户。</p>
     *
     * @throws NullPointerException     当主机名或用户名为 {@code null} 时抛出
     * @throws IllegalArgumentException 当主机名或用户名为空，
     *                                  或端口超出有效范围时抛出
     */
    public SshEndpoint {
        Objects.requireNonNull(hostname, "Hostname must not be null");
        Objects.requireNonNull(username, "Username must not be null");

        hostname = hostname.strip();
        username = username.strip();

        if (hostname.isEmpty()) {
            throw new IllegalArgumentException("Hostname must not be blank");
        }

        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("SSH port must be between 1 and 65535");
        }

        if (username.isEmpty()) {
            throw new IllegalArgumentException("Username must not be blank");
        }
    }
}
