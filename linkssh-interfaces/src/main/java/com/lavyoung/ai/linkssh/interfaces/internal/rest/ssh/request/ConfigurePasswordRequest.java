package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.lavyoung.ai.linkssh.host.SshEndpoint;

import java.util.Arrays;
import java.util.Objects;

/**
 * 持有一次显式保存 SSH 密码请求中的目标快照与短期秘密。
 *
 * <p>由受控 HTTP 解析器创建，不直接交给默认 JSON 自动绑定。
 * 构造时复制密码，原数组仍由创建方清理；
 * 使用方负责关闭本对象，并清理自行取得的密码副本。</p>
 *
 * <p>不修改密码中的空格，不提供已存凭据的读取能力。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class ConfigurePasswordRequest implements AutoCloseable {
    /**
     * 用户录入密码时对应的地址、端口和登录用户名。
     */
    private final SshEndpoint expectedEndpoint;

    /**
     * 本请求拥有的密码副本；关闭后清零并释放引用。
     */
    private char[] password;

    /**
     * 创建一次密码配置请求。
     *
     * <p>复制输入数组，避免创建方清理原数组后破坏本请求。
     * 创建方不得在复制期间并发修改输入数组。</p>
     *
     * @param expectedEndpoint 用户录入密码时的目标快照
     * @param password         短期密码数组，原数组由创建方清理
     * @throws NullPointerException 任一必需参数为空时抛出
     */
    public ConfigurePasswordRequest(SshEndpoint expectedEndpoint, char[] password) {
        this.expectedEndpoint = Objects.requireNonNull(expectedEndpoint, "Expected endpoint must not be null");
        this.password = Objects.requireNonNull(password, "SSH password must not be null").clone();
    }

    /**
     * 由标准 Jackson 绑定平铺的密码配置请求。
     *
     * @param hostname 录入时的主机名或 IP 地址
     * @param port     录入时的 SSH 端口
     * @param username 录入时的登录用户名
     * @param password Jackson 交付的临时密码数组，本方法使用后清理
     * @return 独立持有密码副本的请求
     * @throws NullPointerException     必需参数缺失时抛出
     * @throws IllegalArgumentException 目标地址参数非法时抛出
     */
    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public static ConfigurePasswordRequest fromJson(@JsonProperty(value = "hostname", required = true) String hostname,
                                                    @JsonProperty(value = "port", required = true) int port,
                                                    @JsonProperty(value = "username", required = true) String username,
                                                    @JsonProperty(value = "password", required = true,
                                                        access = JsonProperty.Access.WRITE_ONLY) char[] password) {
        try {
            return new ConfigurePasswordRequest(new SshEndpoint(hostname, port, username), password);
        } finally {
            if (password != null) {
                Arrays.fill(password, (char) 0);
            }
        }
    }

    /**
     * 返回本次录入所针对的配置快照。
     *
     * @return 不包含凭据正文的不可变目标信息
     */
    public SshEndpoint expectedEndpoint() {
        return expectedEndpoint;
    }

    /**
     * 创建供本次应用调用使用的临时密码副本。
     *
     * <p>调用方必须在 finally 中清零返回的数组。
     * 关闭本请求不会清理已经交给调用方的副本。</p>
     *
     * @return 由调用方负责清理的独立密码数组
     * @throws IllegalStateException 本请求已经关闭时抛出
     */
    public synchronized char[] copyPassword() {
        if (password == null) {
            throw new IllegalStateException("Password configuration request has already been closed");
        }
        return password.clone();
    }

    /**
     * 清零本请求拥有的密码数组，并释放引用。
     *
     * <p>允许重复调用，已关闭时不再执行任何操作。</p>
     */
    @Override
    public synchronized void close() {
        if (password == null) {
            return;
        }
        Arrays.fill(password, '\0');
        password = null;
    }

    /**
     * 返回不包含密码或目标信息的固定描述。
     *
     * @return 安全的文本表示
     */
    @Override
    public String toString() {
        return "ConfigurePasswordRequest[redacted]";
    }
}
