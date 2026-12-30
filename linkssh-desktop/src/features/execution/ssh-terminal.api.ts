import {requestJson, requestVoid} from "../../app/api/request";

/** 终端生命周期入口，实时字节仍由 WebSocket 传输。 */
const TERMINALS_PATH = "/api/ssh-terminals";

/**
 * 后端已打开并登记的 Shell/PTY，不代表 WebSocket 已就绪。
 *
 * @author lavyoung
 * @version 0.1.0
 */
export interface SshTerminalResponse {
    /** 后端生成的终端 UUID，供后续绑定 WS 和显式关闭使用。 */
    readonly terminalId: string;

    /** 承载该终端的已认证 SSH 会话 UUID，与 hostId 区分。 */
    readonly sessionId: string;

    /** 后端实际接受的初始字符列数，不是像素宽度。 */
    readonly columns: number;

    /** 后端实际接受的初始字符行数，不是像素高度。 */
    readonly rows: number;
}

/**
 * 在已有 SSH 会话上打开一个交互终端。
 *
 * 只发送父会话和初始字符尺寸；身份、凭据及等待预算由可信后端决定。
 * 请求失败或结果未知时不自动重试，避免重复创建 Shell。
 *
 * @param sessionId 连接成功后取得的 SSH 运行会话 UUID
 * @param columns 初始字符列数，后端允许 1 至 1000
 * @param rows 初始字符行数，后端允许 1 至 1000
 * @returns 已登记终端的标识、父会话及接受的尺寸
 * @throws HTTP、网络或响应解析失败时继续传播
 */
export function openSshTerminal(
    sessionId: string,
    columns: number,
    rows: number,
): Promise<SshTerminalResponse> {
    return requestJson<SshTerminalResponse>(TERMINALS_PATH, {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify({sessionId, columns, rows}),
    });
}

/**
 * 显式关闭交互终端，保留父 SSH 连接。
 *
 * 只有后端确认完成关闭或幂等无操作才成功；不自动重放失败请求。
 * 本方法不直接操作页面状态，也不承担 WS 连接的原生生命周期。
 *
 * @param terminalId 打开终端时由后端返回的终端 UUID
 * @returns 后端已完成本次关闭，无成功响应正文
 * @throws HTTP 或网络失败时继续传播，不能据此清除本地资源记录
 */
export function closeSshTerminal(terminalId: string): Promise<void> {
    return requestVoid(
        `${TERMINALS_PATH}/${encodeURIComponent(terminalId)}`,
        {method: "DELETE"},
    );
}
