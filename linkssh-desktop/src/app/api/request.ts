import {resolveApiUrl} from "./backend-endpoint";

/**
 * 表示后端返回了非成功 HTTP 状态。
 *
 * 界面根据 status 显示国际化文案，不展示底层响应正文。
 */
export class ApiError extends Error {
    /** 后端返回的 HTTP 状态码。 */
    readonly status: number;

    /**
     * 创建安全的 HTTP 失败信息。
     *
     * @param status 后端返回的 HTTP 状态码
     */
    constructor(status: number) {
        super(`API request failed with status ${status}`);
        this.name = "ApiError";
        this.status = status;
    }
}

/**
 * 解析后端地址、发送请求并检查 HTTP 状态。
 *
 * @param path 应用 API 路径
 * @param options 请求方法、请求头、正文及取消信号
 * @returns HTTP 成功响应
 * @throws 地址、取消、网络或 HTTP 失败时向调用方传播
 */
async function request(
    path: string,
    options: RequestInit,
): Promise<Response> {
    options.signal?.throwIfAborted();

    const url = await resolveApiUrl(path);

    options.signal?.throwIfAborted();

    const headers = new Headers(options.headers);
    headers.set("Accept", "application/json");

    const response = await fetch(url, {
        ...options,
        headers,
    });

    if (!response.ok) {
        throw new ApiError(response.status);
    }

    return response;
}

/**
 * 发送请求并读取成功响应中的 JSON。
 *
 * @param path 应用 API 路径
 * @param options 请求参数，可包含取消信号
 * @returns 接口返回的 JSON 数据
 * @throws 地址、HTTP、网络、取消或 JSON 解析失败时传播
 */
export async function requestJson<T>(
    path: string,
    options: RequestInit = {},
): Promise<T> {
    const response = await request(path, options);
    return await response.json() as T;
}

/**
 * 发送无需读取成功响应正文的请求。
 *
 * 适用于更新、删除等返回 HTTP 204 的接口。
 *
 * @param path 应用 API 路径
 * @param options 请求参数，可包含取消信号
 * @returns 请求成功完成
 * @throws 地址、HTTP、网络或取消失败时传播
 */
export async function requestVoid(
    path: string,
    options: RequestInit = {},
): Promise<void> {
    await request(path, options);
}
