import {requestJson, requestVoid} from "../../app/api/request";
import type {HostResponse} from "./host.api";

/**
 * 后端探测返回的服务器身份及目标快照。
 *
 * 数据仅表示待用户核对，不表示已经信任服务器或登录成功。
 */
export interface HostKeyChallengeResponse extends Pick<
    HostResponse, "hostId" | "hostname" | "port" | "username"
> {
    /** 后端签发的短期、单次确认标识，仅用于当前确认交互。 */
    confirmationId: string;

    /** 服务器公钥算法，例如 ssh-ed25519。 */
    keyAlgorithm: string;

    /** 供用户通过可信渠道核对的 SHA-256 公钥指纹。 */
    fingerprint: string;

    /** 后端确认记录的到期时间，采用 ISO 8601 字符串。 */
    expiresAt: string;
}

/**
 * 探测已保存主机的服务器身份。
 *
 * 不提交登录密码，不保存信任；
 * 请求取消不保证后端探测已经撤销。
 *
 * @param hostId 已保存主机的 UUID
 * @param signal 可选的请求取消信号
 * @returns 待用户核对的服务器身份和确认标识
 * @throws HTTP、网络或取消错误继续向调用方传播
 */
export function probeHostKey(
    hostId: string,
    signal?: AbortSignal,
): Promise<HostKeyChallengeResponse> {
    return requestJson<HostKeyChallengeResponse>(
        `/api/hosts/${encodeURIComponent(hostId)}/host-key/probe`,
        {method: "POST", signal},
    );
}

/**
 * 提交用户对当前探测结果的明确确认。
 *
 * 主机标识和确认标识取自同一份结果；
 * 正文只发送 confirmationId，不自动重试确认，
 * 不记录或持久化确认标识。
 *
 * @param challenge 用户正在核对的探测结果
 * @param signal 可选的取消信号，取消不代表保存操作已回滚
 * @returns 后端确认保存完成，无响应正文
 * @throws HTTP、网络或取消错误继续向调用方传播
 */
export function confirmHostKey(
    challenge: Readonly<HostKeyChallengeResponse>,
    signal?: AbortSignal,
): Promise<void> {
    return requestVoid(
        `/api/hosts/${encodeURIComponent(challenge.hostId)}/host-key/confirm`,
        {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({
                confirmationId: challenge.confirmationId,
            }),
            signal,
        },
    );
}
