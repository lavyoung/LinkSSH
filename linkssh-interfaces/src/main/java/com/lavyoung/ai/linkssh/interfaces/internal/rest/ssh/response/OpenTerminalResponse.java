package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.response;

import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示已经成功打开并登记的交互终端。
 *
 * <p>只包含终端标识、所属连接和初始字符尺寸。
 * 不表示实时数据连接已建立，也不保证已经收到 Shell 提示符。</p>
 *
 * @param terminalId 后端生成的终端标识
 * @param sessionId  承载该终端的 SSH 连接标识
 * @param columns    打开终端时采用的字符列数
 * @param rows       打开终端时采用的字符行数
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
public record OpenTerminalResponse(
    UUID terminalId,
    UUID sessionId,
    int columns,
    int rows
) {
    /**
     * 将公开应用用例的打开结果转换为 HTTP 响应。
     *
     * @param opened 已成功打开并完成登记的终端结果
     * @return 不包含底层 SSH 类型或凭据的响应
     * @throws NullPointerException 当打开结果为空时抛出
     */
    public static OpenTerminalResponse from(SshTerminalManagement.Opened opened) {
        Objects.requireNonNull(opened, "Opened terminal must not be null");
        return new OpenTerminalResponse(
            opened.terminalId().value(),
            opened.sessionId().value(),
            opened.size().columns(),
            opened.size().rows()
        );
    }
}
