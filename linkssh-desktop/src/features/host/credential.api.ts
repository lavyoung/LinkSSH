import {requestVoid} from "../../app/api/request";
import type {HostResponse} from "./host.api";

/**
 * 用户开始录入密码时看到的主机目标。
 *
 * 不包含密码、凭据引用或信任状态。
 */
export type CredentialTarget = Readonly<Pick<
    HostResponse, "hostId" | "hostname" | "port" | "username"
>>;

/**
 * 显式保存 SSH 密码并关联到录入时的目标快照。
 *
 * 不覆盖已有凭据、不授予服务器信任，也不建立 SSH 会话。
 * 密码保持原始内容，不做 trim，不记录或持久化到客户端状态。
 *
 * 调用方在提交后清空输入控件并释放引用；
 * 不保证 JavaScript 字符串能够物理清零。
 *
 * @param target 用户开始录入时的主机详情快照
 * @param password 用户明确选择保存的密码，只用于本次提交
 * @returns 后端保存与关联完成，无响应正文
 * @throws HTTP 或网络错误继续传播，结果未知时不自动重试
 */
export function configureHostPassword(
    target: CredentialTarget,
    password: string,
): Promise<void> {
    return requestVoid(
        `/api/hosts/${encodeURIComponent(target.hostId)}/credential/password`,
        {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({
                hostname: target.hostname,
                port: target.port,
                username: target.username,
                password,
            }),
        },
    );
}
