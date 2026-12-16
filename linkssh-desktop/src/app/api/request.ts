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
    readonly status: number;

    constructor(status: number) {
        super(`API request failed with status ${status}`);
        this.name = "ApiError";
        this.status = status;
    }
}

/**
 * 发起请求，并读取成功响应中的 JSON。
 *
 * @param path 以 /api 开头的接口路径
 * @param options 请求参数，可包含取消信号
 * @returns 接口返回的 JSON 数据
 */
export async function requestJson<T>(
    path: string,
    options: RequestInit = {},
): Promise<T> {
    const headers = new Headers(options.headers);
    headers.set("Accept", "application/json");

    const response = await fetch(`${API_BASE_URL}${path}`, {
        ...options,
        headers,
    });

    if (!response.ok) {
        throw new ApiError(response.status);
    }

    return await response.json() as T;
}
