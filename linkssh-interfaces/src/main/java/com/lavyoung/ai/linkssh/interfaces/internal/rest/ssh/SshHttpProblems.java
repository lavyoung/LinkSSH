package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.interfaces.HttpProblemDefinition;
import org.springframework.http.HttpStatus;

/**
 * 集中维护本功能实际使用的错误定义；翻译来自资源，不保存请求状态或响应。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 * @since 0.1.0
 */
public enum SshHttpProblems implements HttpProblemDefinition {
    /**
     * 协议错误 EXECUTION.HOST_KEY_ENDPOINT_CHANGED。
     */
    HOST_KEY_ENDPOINT_CHANGED(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_ENDPOINT_CHANGED"),
    /**
     * 协议错误 EXECUTION.HOST_ALREADY_TRUSTED。
     */
    HOST_ALREADY_TRUSTED(HttpStatus.CONFLICT, "EXECUTION.HOST_ALREADY_TRUSTED"),
    /**
     * 协议错误 EXECUTION.HOST_KEY_PROBE_BUSY。
     */
    HOST_KEY_PROBE_BUSY(HttpStatus.SERVICE_UNAVAILABLE, "EXECUTION.HOST_KEY_PROBE_BUSY"),
    /**
     * 协议错误 EXECUTION.HOST_KEY_CONFIRMATION_INVALID。
     */
    HOST_KEY_CONFIRMATION_INVALID(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_CONFIRMATION_INVALID"),
    /**
     * 协议错误 EXECUTION.HOST_KEY_CONFLICT。
     */
    HOST_KEY_CONFLICT(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_CONFLICT"),
    /**
     * 协议错误 EXECUTION.CONFIGURATION_REQUIRED。
     */
    CONFIGURATION_REQUIRED(HttpStatus.CONFLICT, "EXECUTION.CONFIGURATION_REQUIRED"),
    /**
     * 协议错误 EXECUTION.CREDENTIAL_UNAVAILABLE。
     */
    CREDENTIAL_UNAVAILABLE(HttpStatus.CONFLICT, "EXECUTION.CREDENTIAL_UNAVAILABLE"),
    /**
     * 协议错误 EXECUTION.HOST_KEY_MISMATCH。
     */
    HOST_KEY_MISMATCH(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_MISMATCH"),
    /**
     * 协议错误 EXECUTION.AUTHENTICATION_FAILED。
     */
    AUTHENTICATION_FAILED(HttpStatus.UNPROCESSABLE_CONTENT, "EXECUTION.AUTHENTICATION_FAILED"),
    /**
     * 协议错误 EXECUTION.CONNECTION_TIMEOUT。
     */
    CONNECTION_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "EXECUTION.CONNECTION_TIMEOUT"),
    /**
     * 协议错误 EXECUTION.HOST_UNREACHABLE。
     */
    HOST_UNREACHABLE(HttpStatus.BAD_GATEWAY, "EXECUTION.HOST_UNREACHABLE"),
    /**
     * 协议错误 EXECUTION.CLIENT_UNAVAILABLE。
     */
    CLIENT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "EXECUTION.CLIENT_UNAVAILABLE"),
    /**
     * 协议错误 EXECUTION.UNEXPECTED_FAILURE。
     */
    UNEXPECTED_FAILURE(HttpStatus.INTERNAL_SERVER_ERROR, "EXECUTION.UNEXPECTED_FAILURE"),
    /**
     * 请求未创建连接：会话标识已占用或连接容量已满。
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
     * 未预期公钥探测故障。
     */
    PROBE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "EXECUTION.HOST_KEY_PROBE_FAILED"),

    /**
     * 录入密码期间，主机目标配置已经变化。
     */
    CREDENTIAL_ENDPOINT_CHANGED(HttpStatus.CONFLICT, "EXECUTION.CREDENTIAL_ENDPOINT_CHANGED"),

    /**
     * 主机已经关联另一份凭据，当前操作不覆盖。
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
    TERMINAL_CAPACITY_EXCEEDED(HttpStatus.SERVICE_UNAVAILABLE, "EXECUTION.TERMINAL_CAPACITY_EXCEEDED");

    private final HttpStatus status;
    private final String code;

    SshHttpProblems(HttpStatus status, String code) {
        this.status = status;
        this.code = code;
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String code() {
        return code;
    }
}
