import {invoke, isTauri} from "@tauri-apps/api/core";
import {resolveApiUrl} from "./backend-endpoint";

/**
 * 表示认证初始化或请求目标校验失败。
 *
 * 界面不展示原始 cause。
 */
export class BackendAuthorizationError extends Error {
    /** 内部诊断原因，不进入界面或普通日志。 */
    readonly cause: unknown;

    constructor(cause: unknown) {
        super("Backend request authorization failed");
        this.name = "BackendAuthorizationError";
        this.cause = cause;
    }
}

/**
 * 为当前请求临时获取原生认证值。
 *
 * 不缓存认证，不写入 Store 或持久化存储。
 *
 * @param requestUrl 已解析的完整请求地址
 * @returns 本地 Bearer 请求头值；没有本地认证时返回 null
 * @throws 原生查询或目标校验失败时抛出
 */
export async function loadBackendAuthorization(
    requestUrl: string,
): Promise<string | null> {
    if (!isTauri()) {
        return null;
    }

    try {
        const apiRoot = new URL(await resolveApiUrl("/api"));
        const target = new URL(requestUrl);

        const belongsToApi =
            target.pathname === apiRoot.pathname ||
            target.pathname.startsWith(`${apiRoot.pathname}/`);

        if (
            target.origin !== apiRoot.origin ||
            target.username ||
            target.password ||
            target.hash ||
            !belongsToApi
        ) {
            throw new Error("Request target does not match backend endpoint");
        }

        const authorization = await invoke<unknown>(
            "get_backend_authorization",
        );

        if (authorization === null) {
            return null;
        }

        if (
            typeof authorization !== "string" ||
            !/^Bearer [0-9a-f]{64}$/.test(authorization)
        ) {
            throw new Error("Invalid native authorization response");
        }

        const port = Number(apiRoot.port || "80");

        if (
            apiRoot.protocol !== "http:" ||
            apiRoot.hostname !== "127.0.0.1" ||
            apiRoot.pathname !== "/api" ||
            port < 1 ||
            port > 65535
        ) {
            throw new Error("Local authorization requires its loopback endpoint");
        }

        return authorization;
    } catch (cause) {
        throw new BackendAuthorizationError(cause);
    }
}
