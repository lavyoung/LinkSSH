import {requestJson, requestVoid} from "../../app/api/request";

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
 * 创建与完整更新主机时提交的配置。
 *
 * 主机标识由后端生成或通过更新路径提供，不进入请求正文。
 */
export type HostConfigurationRequest = Pick<
    HostResponse,
    | "displayName"
    | "hostname"
    | "port"
    | "username"
    | "credentialReference"
    | "expectedHostKeyFingerprint"
>;

/** 创建主机成功后的响应。 */
export interface CreateHostResponse {
    /** 后端生成的新主机配置 UUID。 */
    hostId: string;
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

/**
 * 创建主机配置，不创建凭据或建立 SSH 会话。
 *
 * @param configuration 待保存的完整主机配置
 * @returns 后端生成的主机配置标识
 * @throws HTTP 或网络失败时向调用方传播异常
 */
export function createHost(
    configuration: HostConfigurationRequest,
): Promise<CreateHostResponse> {
    return requestJson<CreateHostResponse>("/api/hosts", {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify(configuration),
    });
}

/**
 * 完整替换指定主机的配置。
 *
 * @param hostId 待更新的主机配置 UUID
 * @param configuration 更新后的完整配置，不是局部补丁
 * @returns 更新成功完成，无响应正文
 * @throws 主机不存在时抛出状态为 404 的 ApiError，其他请求异常继续传播
 */
export function updateHost(
    hostId: string,
    configuration: HostConfigurationRequest,
): Promise<void> {
    return requestVoid(`/api/hosts/${encodeURIComponent(hostId)}`, {
        method: "PUT",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify(configuration),
    });
}

/**
 * 删除指定主机的配置，不隐式删除凭据或关闭已有 SSH 会话。
 *
 * @param hostId 待删除的主机配置 UUID
 * @returns 删除成功完成，无响应正文
 * @throws 主机不存在时抛出状态为 404 的 ApiError，其他请求异常继续传播
 */
export function deleteHost(hostId: string): Promise<void> {
    return requestVoid(`/api/hosts/${encodeURIComponent(hostId)}`, {
        method: "DELETE",
    });
}
