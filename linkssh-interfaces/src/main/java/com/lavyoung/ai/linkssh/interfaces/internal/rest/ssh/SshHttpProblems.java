package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.interfaces.HttpProblemDefinition;
import org.springframework.http.HttpStatus;

/**
 * 集中维护 SSH HTTP 入口实际使用的错误定义。
 *
 * <p>只保存稳定错误码及 HTTP 状态，翻译来自语言资源，
 * 不保存请求状态或可变响应。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 * @since 0.1.0
 */
public enum SshHttpProblems implements HttpProblemDefinition {

    /**
     * 确认期间主机连接目标已经变化。
     */
    HOST_KEY_ENDPOINT_CHANGED(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_ENDPOINT_CHANGED"),

    /**
     * 主机已经保存服务器身份。
     */
    HOST_ALREADY_TRUSTED(HttpStatus.CONFLICT, "EXECUTION.HOST_ALREADY_TRUSTED"),

    /**
     * 公钥探测容量不足。
     */
    HOST_KEY_PROBE_BUSY(HttpStatus.SERVICE_UNAVAILABLE, "EXECUTION.HOST_KEY_PROBE_BUSY"),

    /**
     * 公钥确认请求无效或已经过期。
     */
    HOST_KEY_CONFIRMATION_INVALID(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_CONFIRMATION_INVALID"),

    /**
     * 已保存的服务器身份与当前确认发生冲突。
     */
    HOST_KEY_CONFLICT(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_CONFLICT"),

    /**
     * 主机尚未完成连接配置。
     */
    CONFIGURATION_REQUIRED(HttpStatus.CONFLICT, "EXECUTION.CONFIGURATION_REQUIRED"),

    /**
     * 连接需要的凭据当前不可用。
     */
    CREDENTIAL_UNAVAILABLE(HttpStatus.CONFLICT, "EXECUTION.CREDENTIAL_UNAVAILABLE"),

    /**
     * 服务器公钥与已信任身份不匹配。
     */
    HOST_KEY_MISMATCH(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_MISMATCH"),

    /**
     * SSH 身份认证失败。
     */
    AUTHENTICATION_FAILED(HttpStatus.UNPROCESSABLE_CONTENT, "EXECUTION.AUTHENTICATION_FAILED"),

    /**
     * SSH 连接超时。
     */
    CONNECTION_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "EXECUTION.CONNECTION_TIMEOUT"),

    /**
     * SSH 目标不可达。
     */
    HOST_UNREACHABLE(HttpStatus.BAD_GATEWAY, "EXECUTION.HOST_UNREACHABLE"),

    /**
     * SSH 客户端当前不可用。
     */
    CLIENT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "EXECUTION.CLIENT_UNAVAILABLE"),

    /**
     * SSH 连接发生未预期故障。
     */
    UNEXPECTED_FAILURE(HttpStatus.INTERNAL_SERVER_ERROR, "EXECUTION.UNEXPECTED_FAILURE"),

    /**
     * 会话标识已占用或连接容量已满。
     */
    SESSION_BUSY(HttpStatus.SERVICE_UNAVAILABLE, "EXECUTION.SESSION_BUSY"),

    /**
     * 运行会话不存在。
     */
    SESSION_NOT_FOUND(HttpStatus.NOT_FOUND, "EXECUTION.SESSION_NOT_FOUND"),

    /**
     * 公钥探测超时。
     */
    PROBE_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "EXECUTION.HOST_KEY_PROBE_TIMEOUT"),

    /**
     * 公钥探测目标不可达。
     */
    PROBE_UNREACHABLE(HttpStatus.BAD_GATEWAY, "EXECUTION.HOST_KEY_PROBE_UNREACHABLE"),

    /**
     * 公钥探测发生未预期故障。
     */
    PROBE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "EXECUTION.HOST_KEY_PROBE_FAILED"),

    /**
     * 录入密码期间主机连接目标已经变化。
     */
    CREDENTIAL_ENDPOINT_CHANGED(HttpStatus.CONFLICT, "EXECUTION.CREDENTIAL_ENDPOINT_CHANGED"),

    /**
     * 主机已经关联另一份凭据。
     */
    CREDENTIAL_ALREADY_CONFIGURED(HttpStatus.CONFLICT, "EXECUTION.CREDENTIAL_ALREADY_CONFIGURED"),

    /**
     * 父连接不可用于打开终端，不泄露具体归属。
     */
    SESSION_NOT_AVAILABLE(HttpStatus.NOT_FOUND, "EXECUTION.SESSION_NOT_AVAILABLE"),

    /**
     * 同一父连接已有终端或正在打开终端。
     */
    TERMINAL_ALREADY_OPEN(HttpStatus.CONFLICT, "EXECUTION.TERMINAL_ALREADY_OPEN"),

    /**
     * 打开中与活动终端共同占用的容量已满。
     */
    TERMINAL_CAPACITY_EXCEEDED(HttpStatus.SERVICE_UNAVAILABLE, "EXECUTION.TERMINAL_CAPACITY_EXCEEDED"),

    /**
     * 终端操作发生已知 I/O 技术故障。
     *
     * <p>不表示终端已经释放，也不提供自动重试保证。</p>
     */
    TERMINAL_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "EXECUTION.TERMINAL_FAILED"),

    /**
     * 终端当前不可绑定，统一隐藏未知、无权及已被占用的状态。
     */
    TERMINAL_NOT_AVAILABLE(HttpStatus.NOT_FOUND, "EXECUTION.TERMINAL_NOT_AVAILABLE");

    /**
     * 对外返回的 HTTP 状态。
     */
    private final HttpStatus status;

    /**
     * 客户端识别的稳定错误码。
     */
    private final String code;

    SshHttpProblems(HttpStatus status, String code) {
        this.status = status;
        this.code = code;
    }

    /**
     * 返回该错误定义对应的 HTTP 状态。
     *
     * @return HTTP 状态
     */
    @Override
    public HttpStatus status() {
        return status;
    }

    /**
     * 返回不随语言变化的错误码。
     *
     * @return 稳定错误码
     */
    @Override
    public String code() {
        return code;
    }
}
