package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * 接收在已认证 SSH 连接上打开交互终端的 HTTP 请求。
 *
 * <p>调用者身份由认证入口提供，终端标识由后端生成。
 * 请求只指定父连接和初始字符尺寸，不携带主机登录凭据。</p>
 *
 * @param sessionId 已建立且属于当前调用者的 SSH 连接标识
 * @param columns   初始字符列数
 * @param rows      初始字符行数
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
public record OpenTerminalRequest(
    @NotNull UUID sessionId,
    @NotNull @Min(1) @Max(SshTerminalSize.MAX_COLUMNS) Integer columns,
    @NotNull @Min(1) @Max(SshTerminalSize.MAX_ROWS) Integer rows
) {
}
