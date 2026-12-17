/**
 * 当前构建使用的后端地址。
 *
 * 开发时默认使用同源 /api，由 Vite 代理转发。
 * VITE_API_BASE_URL 仅保存非敏感服务地址。
 */
const API_BASE_URL = (
    import.meta.env.VITE_API_BASE_URL ?? ""
).trim().replace(/\/+$/, "");

/**
 * 表示后端返回了非成功 HTTP 状态。
 *
 * message 是内部诊断标记，界面应根据 status 显示国际化文案。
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
 * 发送请求并检查 HTTP 状态。
 *
 * @param path 以 /api 开头的接口路径
 * @param options 请求方法、请求头、正文和取消信号
 * @returns HTTP 成功响应，正文由调用方决定如何读取
 * @throws 当 HTTP 状态非成功时抛出 ApiError；网络异常继续传播
 */
async function request(
    path: string,
    options: RequestInit,
): Promise<Response> {
    const headers = new Headers(options.headers);
    headers.set("Accept", "application/json");

    const response = await fetch(`${API_BASE_URL}${path}`, {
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
 * @param path 以 /api 开头的接口路径
 * @param options 请求参数，可包含取消信号
 * @returns 接口返回的 JSON 数据
 * @throws HTTP、网络或 JSON 解析失败时向调用方传播异常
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
 * @param path 以 /api 开头的接口路径
 * @param options 请求参数，可包含取消信号
 * @returns 请求成功完成，不返回业务数据
 * @throws HTTP 或网络失败时向调用方传播异常
 */
export async function requestVoid(
    path: string,
    options: RequestInit = {},
): Promise<void> {
    await request(path, options);
}
