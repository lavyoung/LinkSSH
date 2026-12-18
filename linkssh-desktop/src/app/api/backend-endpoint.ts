import {invoke, isTauri} from "@tauri-apps/api/core";

/**
 * 当前应用启动周期内的地址查询。
 *
 * 同时缓存成功与失败；重新加载应用后重新查询。
 * 不持久化地址，也不提供运行时地址切换。
 */
let baseUrlPromise: Promise<string> | undefined;

/**
 * 表示后端地址初始化失败。
 *
 * 界面只使用统一错误状态，不展示原始 cause。
 */
export class BackendEndpointError extends Error {
    /** 保留内部诊断原因，不用于界面文案。 */
    readonly cause: unknown;

    constructor(cause: unknown) {
        super("Backend endpoint initialization failed");
        this.name = "BackendEndpointError";
        this.cause = cause;
    }
}

/**
 * 校验服务根地址并移除末尾斜杠。
 *
 * 保留反向代理路径前缀。
 *
 * @param value 原生端或开发配置提供的服务根地址
 * @returns 规范化后的地址
 */
function normalizeBaseUrl(value: string): string {
    const url = new URL(value.trim());

    if (
        !["http:", "https:"].includes(url.protocol) ||
        !url.hostname ||
        url.username ||
        url.password ||
        url.search ||
        url.hash ||
        url.href.includes("?") ||
        url.href.includes("#")
    ) {
        throw new Error("Invalid backend service URL");
    }

    return url.href.replace(/\/+$/, "");
}

/**
 * 获取当前运行环境提供的后端地址。
 *
 * 桌面只接受原生结果；浏览器开发环境可使用 Vite 代理。
 * 原生查询失败不会转向开发地址。
 */
async function loadBaseUrl(): Promise<string> {
    try {
        if (isTauri()) {
            const endpoint = await invoke<unknown>("get_backend_endpoint");

            if (
                typeof endpoint !== "object" ||
                endpoint === null ||
                !("baseUrl" in endpoint) ||
                typeof endpoint.baseUrl !== "string"
            ) {
                throw new Error("Invalid backend endpoint response");
            }

            return normalizeBaseUrl(endpoint.baseUrl);
        }

        if (!import.meta.env.DEV) {
            throw new Error("Native backend endpoint is unavailable");
        }

        const configured = (
            import.meta.env.VITE_API_BASE_URL ?? ""
        ).trim();

        return configured ? normalizeBaseUrl(configured) : "";
    } catch (cause) {
        throw new BackendEndpointError(cause);
    }
}

/**
 * 为应用 API 路径解析请求地址。
 *
 * @param path 以 /api 或 /api/ 开头的应用接口路径
 * @returns 保留服务部署路径前缀的请求地址
 * @throws 地址初始化失败或接口路径无效时抛出
 */
export async function resolveApiUrl(path: string): Promise<string> {
    if (path !== "/api" && !path.startsWith("/api/")) {
        throw new TypeError("Application API path must start with /api");
    }

    baseUrlPromise ??= loadBaseUrl();

    const baseUrl = await baseUrlPromise;
    return `${baseUrl}${path}`;
}
