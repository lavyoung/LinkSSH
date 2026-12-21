import {loadBackendAuthorization} from "./backend-authorization";
import {backendLanguage} from "./backend-language";
import {resolveApiUrl} from "./backend-endpoint";
import {assertLocalApiSessionUsable, useLocalApiSessionStore,} from "./local-api-session.store";

/** 错误正文的读取上限，避免无限读取非预期响应。 */
const MAX_PROBLEM_BYTES = 8 * 1024;

/** 公共错误码的格式和长度约束，不绑定具体业务码清单。 */
const ERROR_CODE_PATTERN = /^[A-Z][A-Z0-9_]*(?:\.[A-Z][A-Z0-9_]*)+$/;

/**
 * 表示后端返回非成功 HTTP 状态。
 *
 * 不保留后端 detail、message 或原始响应正文。
 */
export class ApiError extends Error {
    /** 后端返回的 HTTP 状态码。 */
    readonly status: number;

    /** 合法公共错误码，缺失或非法时为 undefined。 */
    readonly code: string | undefined;

    /** 本次请求使用的本地会话是否被明确拒绝。 */
    readonly localSessionRejected: boolean;

    /**
     * 创建安全的 HTTP 失败信息。
     *
     * @param status 后端返回的 HTTP 状态码
     * @param code 经过格式校验的公共错误码
     * @param usedLocalSession 当前请求是否使用原生本地会话认证
     */
    constructor(
        status: number,
        code?: string,
        usedLocalSession = false,
    ) {
        super(`API request failed with status ${status}`);
        this.name = "ApiError";
        this.status = status;
        this.code = code;
        this.localSessionRejected =
            usedLocalSession &&
            status === 401 &&
            code === "LOCAL_API.UNAUTHORIZED";
    }
}

/**
 * 从有限大小的 ProblemDetail 正文中提取公共错误码。
 *
 * 正文缺失、非法、读取失败或超限时继续按 HTTP 状态处理。
 * 取消信号继续传播，不保留正文及解析异常中的响应片段。
 *
 * @param response 非成功 HTTP 响应
 * @param signal 当前请求的取消信号
 * @returns 合法错误码，无法提取时为 undefined
 */
async function readProblemCode(
    response: Response,
    signal?: AbortSignal | null,
): Promise<string | undefined> {
    const mediaType = response.headers
        .get("Content-Type")
        ?.split(";")[0]
        .trim()
        .toLowerCase();

    if (mediaType !== "application/problem+json" || !response.body) {
        return undefined;
    }

    const reader = response.body.getReader();
    const buffer = new Uint8Array(MAX_PROBLEM_BYTES);
    let length = 0;

    try {
        while (true) {
            signal?.throwIfAborted();

            const chunk = await reader.read();
            if (chunk.done) {
                break;
            }

            if (length + chunk.value.byteLength > MAX_PROBLEM_BYTES) {
                return undefined;
            }

            buffer.set(chunk.value, length);
            length += chunk.value.byteLength;
        }

        signal?.throwIfAborted();

        const text = new TextDecoder("utf-8", {fatal: true})
            .decode(buffer.subarray(0, length));
        const problem: unknown = JSON.parse(text);

        if (
            typeof problem !== "object" ||
            problem === null ||
            Array.isArray(problem) ||
            !("code" in problem)
        ) {
            return undefined;
        }

        const code = problem.code;

        if (
            typeof code !== "string" ||
            code.length > 128 ||
            !ERROR_CODE_PATTERN.test(code)
        ) {
            return undefined;
        }

        return code;
    } catch (failure) {
        signal?.throwIfAborted();

        if (failure instanceof DOMException && failure.name === "AbortError") {
            throw failure;
        }

        return undefined;
    } finally {
        // 清理失败不覆盖原有 HTTP 错误。
        void reader.cancel().catch(() => undefined);
        reader.releaseLock();
    }
}

/**
 * 检查会话、解析地址、获取临时认证并发送请求。
 *
 * @param path 应用 API 路径
 * @param options 请求方法、请求头、正文及取消信号
 * @returns HTTP 成功响应
 * @throws 已知会话失效、地址、认证、取消、网络或 HTTP 失败时传播
 */
async function request(
    path: string,
    options: RequestInit,
): Promise<Response> {
    options.signal?.throwIfAborted();
    assertLocalApiSessionUsable();

    const url = await resolveApiUrl(path);
    options.signal?.throwIfAborted();
    assertLocalApiSessionUsable();

    const headers = new Headers(options.headers);
    headers.set("Accept", "application/json");
    headers.set("Accept-Language", backendLanguage());

    let authorization: string | null = null;

    try {
        authorization = await loadBackendAuthorization(url);
        options.signal?.throwIfAborted();
        assertLocalApiSessionUsable();

        const usedLocalSession = authorization !== null;

        if (authorization !== null) {
            headers.set("Authorization", authorization);
        }

        const response = await fetch(url, {
            ...options,
            headers,
            redirect: "error",
        });

        if (!response.ok) {
            const code = await readProblemCode(response, options.signal);
            options.signal?.throwIfAborted();

            const failure = new ApiError(
                response.status,
                code,
                usedLocalSession,
            );

            if (failure.localSessionRejected) {
                useLocalApiSessionStore.getState().reject();
            }

            throw failure;
        }

        return response;
    } finally {
        headers.delete("Authorization");
        authorization = null;
    }
}

/**
 * 发送请求并解析成功响应中的 JSON。
 *
 * @param path 应用 API 路径
 * @param options 请求参数，可包含取消信号
 * @returns 接口返回的 JSON 数据
 * @throws 请求或 JSON 解析失败时传播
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
 * @param path 应用 API 路径
 * @param options 请求参数，可包含取消信号
 * @returns 请求成功完成
 * @throws 请求失败时传播
 */
export async function requestVoid(
    path: string,
    options: RequestInit = {},
): Promise<void> {
    await request(path, options);
}
