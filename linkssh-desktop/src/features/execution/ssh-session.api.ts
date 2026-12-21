import {requestJson, requestVoid} from "../../app/api/request.ts";

/** 后端 SSH 会话生命周期，与主机配置状态分别维护。 */
export type SshSessionStatus =
    | "CONNECTING"
    | "CONNECTED"
    | "DISCONNECTING"
    | "DISCONNECTED"
    | "FAILED";

/** 后端当前进程中的 SSH 会话状态，不包含凭据。 */
export interface SshSessionResponse {
    /** 后端生成的运行会话 UUID，不是主机配置 UUID。 */
    sessionId: string;

    /** 本次连接或查询返回的生命周期状态。 */
    status: SshSessionStatus;
}

/**
 * 根据已保存主机建立 SSH 会话。
 *
 * 仅提交主机标识，凭据和主机信任由后端检查。
 * 请求失败或结果未知时不自动重试。
 *
 * @param hostId 已保存的主机配置 UUID
 * @returns 后端生成的会话标识及实际状态
 * @throws HTTP 或网络错误继续传播，缺少配置由稳定错误码表达
 */
export function connectSshSession(
    hostId: string,
): Promise<SshSessionResponse> {
    return requestJson<SshSessionResponse>("/api/ssh-sessions", {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify({hostId}),
    });
}

/**
 * 查询当前后端进程中的指定会话。
 *
 * @param sessionId 已知的 SSH 运行会话 UUID
 * @param signal 可选的查询取消信号
 * @returns 当前会话状态
 * @throws 会话不存在时传播 404，其他 HTTP、网络或取消错误继续传播
 */
export function getSshSession(
    sessionId: string,
    signal?: AbortSignal,
): Promise<SshSessionResponse> {
    return requestJson<SshSessionResponse>(
        `/api/ssh-sessions/${encodeURIComponent(sessionId)}`,
        {signal},
    );
}

/**
 * 显式断开指定 SSH 会话。
 *
 * 会话不存在或已经关闭时，后端仍返回 204。
 * 不删除主机配置或凭据，失败时不伪报断开成功，不自动重试。
 *
 * @param sessionId 需要关闭的 SSH 运行会话 UUID
 * @returns 后端断开用例完成，无响应正文
 * @throws HTTP 或网络错误继续传播
 */
export function disconnectSshSession(sessionId: string): Promise<void> {
    return requestVoid(
        `/api/ssh-sessions/${encodeURIComponent(sessionId)}`,
        {method: "DELETE"},
    );
}
