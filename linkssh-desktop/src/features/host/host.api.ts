import {requestJson} from "../../app/api/request";

/**
 * 主机查询接口返回的数据。
 *
 * 对应后端 HostResponse，凭据只包含引用。
 */
export interface HostResponse {
    /** 主机配置 UUID。 */
    hostId: string;

    /** 用户可识别的显示名称。 */
    displayName: string;

    /** 主机名或 IP 地址。 */
    hostname: string;

    /** SSH 服务端口。 */
    port: number;

    /** SSH 登录用户名。 */
    username: string;

    /** 凭据存储中的 UUID 引用。 */
    credentialReference: string;

    /** 已确认的主机公钥指纹。 */
    expectedHostKeyFingerprint: string;
}

/**
 * 查询全部已保存的主机配置。
 *
 * @param signal 可选的请求取消信号
 * @returns 主机列表，没有数据时为空数组
 */
export function getHosts(
    signal?: AbortSignal,
): Promise<HostResponse[]> {
    return requestJson<HostResponse[]>("/api/hosts", {signal});
}

/**
 * 查询指定主机配置。
 *
 * @param hostId 主机配置 UUID
 * @param signal 可选的请求取消信号
 * @returns 主机详情，不存在时抛出状态为 404 的 ApiError
 */
export function getHost(
    hostId: string,
    signal?: AbortSignal,
): Promise<HostResponse> {
    return requestJson<HostResponse>(
        `/api/hosts/${encodeURIComponent(hostId)}`,
        {signal},
    );
}
