import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";
import i18next from "i18next";

// 仅使用模拟材料，断言不输出认证正文。
const syntheticHeader = () => "Bearer " + "35".repeat(32);

async function withNative(options, action) {
    const previous = {
        window: Object.getOwnPropertyDescriptor(globalThis, "window"),
        isTauri: Object.getOwnPropertyDescriptor(globalThis, "isTauri"),
        fetch: globalThis.fetch,
    };
    let authorizationCalls = 0;
    let endpointCalls = 0;
    Object.defineProperty(globalThis, "isTauri", { configurable: true, value: true });
    Object.defineProperty(globalThis, "window", { configurable: true, value: {
        __TAURI_INTERNALS__: { invoke: async command => {
            if (command === "get_backend_endpoint") {
                endpointCalls++;
                return options.endpoint ? options.endpoint() : { baseUrl: options.baseUrl ?? "http://127.0.0.1:49152" };
            }
            assert.equal(command, "get_backend_authorization");
            authorizationCalls++;
            return options.authorize ? options.authorize() : syntheticHeader();
        } },
    } });
    const server = await createServer({
        configFile: false, envFile: false,
        server: { middlewareMode: true, hmr: false },
        appType: "custom", logLevel: "silent",
    });
    try {
        const auth = await server.ssrLoadModule("/src/app/api/backend-authorization.ts");
        const request = await server.ssrLoadModule("/src/app/api/request.ts");
        const session = await server.ssrLoadModule("/src/app/api/local-api-session.store.ts");
        await action({ ...auth, ...request, ...session,
            authorizationCalls: () => authorizationCalls, endpointCalls: () => endpointCalls });
    } finally {
        await server.close();
        globalThis.fetch = previous.fetch;
        for (const name of ["window", "isTauri"]) {
            if (previous[name]) Object.defineProperty(globalThis, name, previous[name]);
            else delete globalThis[name];
        }
    }
}

test("每次请求取用本地认证并覆盖外来请求头，结束后释放 Headers 引用", async () => {
    await withNative({}, async api => {
        const captured = [];
        const originalHeaders = new Headers({ Authorization: "synthetic-caller-value" });
        globalThis.fetch = async (url, options) => {
            assert.equal(url, "http://127.0.0.1:49152/api/hosts");
            assert.ok(options.headers.get("Authorization") === syntheticHeader());
            assert.equal(options.redirect, "error");
            captured.push(options.headers);
            return Response.json([]);
        };
        await api.requestJson("/api/hosts", { headers: originalHeaders, redirect: "follow" });
        await api.requestJson("/api/hosts");
        assert.equal(api.authorizationCalls(), 2);
        assert.ok(captured.every(headers => !headers.has("Authorization")));
        assert.ok(originalHeaders.get("Authorization") === "synthetic-caller-value");
    });
});

test("请求统一发送当前界面语言并覆盖外来的语言头", async () => {
    const language = i18next.language;
    const resolvedLanguage = i18next.resolvedLanguage;
    try {
        await withNative({}, async api => {
            const seen = [];
            globalThis.fetch = async (_url, options) => {
                seen.push(options.headers.get("Accept-Language"));
                return Response.json([]);
            };
            i18next.language = i18next.resolvedLanguage = "en-US";
            await api.requestJson("/api/hosts", {headers: {"Accept-Language": "fr-FR"}});
            i18next.language = i18next.resolvedLanguage = "zh-CN";
            await api.requestJson("/api/hosts");
            assert.deepEqual(seen, ["en-US", "zh-CN"]);
        });
    } finally {
        i18next.language = language;
        i18next.resolvedLanguage = resolvedLanguage;
    }
});

test("目标主机、端口、API 前缀或路径逃逸不符时不领取认证", async () => {
    await withNative({}, async api => {
        for (const url of ["http://other.invalid:49152/api/hosts", "http://127.0.0.1:49153/api/hosts",
            "http://127.0.0.1:49152/apix/hosts", "http://127.0.0.1:49152/api/../outside",
            "http://user@127.0.0.1:49152/api/hosts", "http://127.0.0.1:49152/api/hosts#fragment"]) {
            await assert.rejects(api.loadBackendAuthorization(url), api.BackendAuthorizationError);
        }
        assert.equal(api.authorizationCalls(), 0);
    });
});

test("本地认证不得用于远程地址、其他环回主机或代理前缀", async () => {
    for (const baseUrl of ["https://ssh.example.invalid", "http://localhost:49152",
        "http://127.0.0.2:49152", "http://127.0.0.1:49152/proxy", "http://127.0.0.1:0"]) {
        await withNative({ baseUrl }, async api => {
            globalThis.fetch = () => { throw new Error("HTTP must not run"); };
            await assert.rejects(api.requestJson("/api/hosts"), api.BackendAuthorizationError);
        });
    }
});

test("纯客户端 null 契约保留远程代理前缀且不附带本地认证", async () => {
    await withNative({ baseUrl: "https://ssh.example.invalid/team/linkssh", authorize: () => null }, async api => {
        globalThis.fetch = async (url, options) => {
            assert.equal(url, "https://ssh.example.invalid/team/linkssh/api/hosts");
            assert.equal(options.headers.has("Authorization"), false);
            assert.equal(options.redirect, "error");
            return Response.json([]);
        };
        assert.deepEqual(await api.requestJson("/api/hosts"), []);
    });
});

test("认证查询失败保留 cause 且不匿名回退", async () => {
    const cause = new Error("synthetic IPC failure");
    await withNative({ authorize: () => { throw cause; } }, async api => {
        globalThis.fetch = () => { throw new Error("HTTP must not run"); };
        await assert.rejects(api.requestJson("/api/hosts"), error => {
            assert.ok(error instanceof api.BackendAuthorizationError);
            assert.equal(error.cause, cause);
            assert.equal(error.message, "Backend request authorization failed");
            return true;
        });
    });
});

test("非法认证返回不得作为 null 或有效请求头", async () => {
    for (const reply of [undefined, {}, 42, "", "Bearer " + "g".repeat(64), syntheticHeader() + "\n"]) {
        await withNative({ authorize: () => reply }, async api => {
            globalThis.fetch = () => { throw new Error("HTTP must not run"); };
            await assert.rejects(api.requestJson("/api/hosts"), api.BackendAuthorizationError);
        });
    }
});

test("401 不刷新或重试写请求，临时请求头仍被清理", async () => {
    await withNative({}, async api => {
        let calls = 0;
        let headers;
        globalThis.fetch = async (_url, options) => {
            calls++;
            assert.equal(options.method, "POST");
            headers = options.headers;
            return new Response(null, { status: 401 });
        };
        await assert.rejects(api.requestJson("/api/hosts", { method: "POST" }), error =>
            error instanceof api.ApiError && error.status === 401);
        assert.equal(calls, 1);
        assert.equal(api.authorizationCalls(), 1);
        assert.equal(headers.has("Authorization"), false);
    });
});

test("网络或重定向拒绝失败不重试，且清理请求头", async () => {
    await withNative({}, async api => {
        const cause = new TypeError("synthetic redirect refusal");
        let headers;
        let calls = 0;
        globalThis.fetch = async (_url, options) => {
            calls++;
            headers = options.headers;
            assert.equal(options.redirect, "error");
            throw cause;
        };
        await assert.rejects(api.requestVoid("/api/hosts", { redirect: "manual" }), error => error === cause);
        assert.equal(calls, 1);
        assert.equal(headers.has("Authorization"), false);
    });
});

test("等待认证时取消不发送 HTTP，其他并发请求继续", async () => {
    let deliver;
    let notifyStarted;
    const started = new Promise(resolve => { notifyStarted = resolve; });
    let count = 0;
    await withNative({ authorize: () => {
        count++;
        if (count === 1) return new Promise(resolve => { deliver = resolve; notifyStarted(); });
        return syntheticHeader();
    } }, async api => {
        let httpCalls = 0;
        globalThis.fetch = async () => { httpCalls++; return Response.json([]); };
        const controller = new AbortController();
        const cause = new Error("synthetic cancellation");
        const pending = api.requestJson("/api/hosts", { signal: controller.signal });
        await started;
        controller.abort(cause);
        const rejected = assert.rejects(pending, error => error === cause);
        assert.deepEqual(await api.requestJson("/api/hosts"), []);
        deliver(syntheticHeader());
        await rejected;
        assert.equal(httpCalls, 1);
        assert.equal(api.authorizationCalls(), 2);
    });
});

test("本地会话拒绝同时绑定实际认证、401 状态与公共错误码", async () => {
    for (const local of [true, false]) {
        await withNative(local ? {} : {
            baseUrl: "https://ssh.example.invalid/service", authorize: () => null,
        }, async api => {
            for (const [status, code] of [[401, "LOCAL_API.UNAUTHORIZED"],
                [403, "LOCAL_API.UNAUTHORIZED"], [401, "REMOTE.UNAUTHORIZED"],
                [503, "FUTURE.NEW_FAILURE"]]) {
                // 每组代表独立启动周期；仅测试夹具重置，不新增生产恢复入口。
                api.useLocalApiSessionStore.setState({ rejected: false });
                let calls = 0;
                let headers;
                globalThis.fetch = async (_url, options) => {
                    calls++;
                    headers = options.headers;
                    return Response.json({ code, detail: "PRIVATE_DIAGNOSTIC_MARKER" }, {
                        status, headers: { "Content-Type": "application/problem+json; charset=UTF-8" },
                    });
                };
                await assert.rejects(api.requestJson("/api/hosts", { method: "POST" }), error => {
                    assert.ok(error instanceof api.ApiError);
                    assert.equal(error.status, status);
                    assert.equal(error.code, code);
                    assert.equal(error.localSessionRejected, local && status === 401 && code === "LOCAL_API.UNAUTHORIZED");
                    assert.equal((error.message + JSON.stringify(error)).includes("PRIVATE_DIAGNOSTIC_MARKER"), false);
                    return true;
                });
                assert.equal(calls, 1);
                assert.equal(api.useLocalApiSessionStore.getState().rejected,
                    local && status === 401 && code === "LOCAL_API.UNAUTHORIZED");
                assert.equal(headers.has("Authorization"), false);
            }
        });
    }
});

function localRejection() {
    return Response.json({ code: "LOCAL_API.UNAUTHORIZED" }, {
        status: 401, headers: { "Content-Type": "application/problem+json" },
    });
}

test("首次本地拒绝保留 HTTP 错误，后续写请求不领取地址或认证也不发送", async () => {
    await withNative({}, async api => {
        let httpCalls = 0;
        let headers;
        globalThis.fetch = async (_url, options) => {
            httpCalls++;
            headers = options.headers;
            return localRejection();
        };
        await assert.rejects(api.requestJson("/api/hosts", { method: "POST" }), error =>
            error instanceof api.ApiError && error.status === 401 && error.localSessionRejected);
        assert.equal(api.useLocalApiSessionStore.getState().rejected, true);
        const endpointCalls = api.endpointCalls();
        for (const method of ["POST", "PUT", "DELETE"]) {
            await assert.rejects(api.requestVoid("/api/hosts", { method }), api.LocalApiSessionRejectedError);
        }
        assert.equal(httpCalls, 1);
        assert.equal(api.authorizationCalls(), 1);
        assert.equal(api.endpointCalls(), endpointCalls);
        assert.equal(headers.has("Authorization"), false);
    });
});

test("等待地址期间收到会话拒绝后不领取认证", async () => {
    let deliver;
    let started;
    const waiting = new Promise(resolve => { started = resolve; });
    await withNative({ endpoint: () => new Promise(resolve => { deliver = resolve; started(); }) }, async api => {
        let httpCalls = 0;
        globalThis.fetch = async () => { httpCalls++; return Response.json([]); };
        const pending = api.requestVoid("/api/hosts", { method: "POST" });
        const rejected = assert.rejects(pending, api.LocalApiSessionRejectedError);
        await waiting;
        api.useLocalApiSessionStore.getState().reject();
        deliver({ baseUrl: "http://127.0.0.1:49152" });
        await rejected;
        assert.equal(api.authorizationCalls(), 0);
        assert.equal(httpCalls, 0);
    });
});

test("等待认证的写请求在其他请求确认失效后不再发送", async () => {
    let deliver;
    let started;
    let count = 0;
    const waiting = new Promise(resolve => { started = resolve; });
    await withNative({ authorize: () => {
        if (++count === 1) return new Promise(resolve => { deliver = resolve; started(); });
        return syntheticHeader();
    } }, async api => {
        let httpCalls = 0;
        globalThis.fetch = async () => { httpCalls++; return localRejection(); };
        const pending = api.requestVoid("/api/hosts", { method: "POST" });
        const rejected = assert.rejects(pending, api.LocalApiSessionRejectedError);
        await waiting;
        await assert.rejects(api.requestJson("/api/hosts"), error => error instanceof api.ApiError && error.localSessionRejected);
        deliver(syntheticHeader());
        await rejected;
        assert.equal(httpCalls, 1);
        assert.equal(api.authorizationCalls(), 2);
    });
});

test("已经发出的请求保留成功结果且不恢复被拒绝的状态", async () => {
    await withNative({}, async api => {
        let deliver;
        let started;
        let httpCalls = 0;
        const sent = new Promise(resolve => { started = resolve; });
        globalThis.fetch = async () => {
            if (++httpCalls === 1) return new Promise(resolve => { deliver = resolve; started(); });
            return localRejection();
        };
        const pending = api.requestJson("/api/hosts", { method: "POST" });
        await sent;
        await assert.rejects(api.requestJson("/api/hosts"), error => error instanceof api.ApiError && error.localSessionRejected);
        deliver(Response.json({ hostId: "synthetic-created-host" }, { status: 201 }));
        assert.deepEqual(await pending, { hostId: "synthetic-created-host" });
        assert.equal(api.useLocalApiSessionStore.getState().rejected, true);
        assert.equal(httpCalls, 2);
    });
});

test("并发等待期间取消优先保留原取消原因", async () => {
    let deliver;
    let started;
    const waiting = new Promise(resolve => { started = resolve; });
    await withNative({ authorize: () => new Promise(resolve => { deliver = resolve; started(); }) }, async api => {
        let httpCalls = 0;
        globalThis.fetch = async () => { httpCalls++; return Response.json([]); };
        const controller = new AbortController();
        const reason = new Error("synthetic cancellation before dispatch");
        const pending = api.requestVoid("/api/hosts", { method: "POST", signal: controller.signal });
        const rejected = assert.rejects(pending, error => error === reason);
        await waiting;
        api.useLocalApiSessionStore.getState().reject();
        controller.abort(reason);
        deliver(syntheticHeader());
        await rejected;
        assert.equal(httpCalls, 0);
    });
});

test("缺失或不可信的问题正文只保留 HTTP 状态，不误判本地失效", async () => {
    await withNative({}, async api => {
        const bodies = ["", "{", "null", "[]", "42", JSON.stringify({ detail: "PRIVATE_DIAGNOSTIC_MARKER" }),
            ...[null, 42, "", "LOCAL_API", "local_api.unauthorized", " LOCAL_API.UNAUTHORIZED",
                "LOCAL_API.UNAUTHORIZED\n", "A." + "B".repeat(127)].map(code => JSON.stringify({ code }))];
        for (const body of bodies) {
            globalThis.fetch = async () => new Response(body, {
                status: 401, headers: { "Content-Type": "application/problem+json" },
            });
            await assert.rejects(api.requestVoid("/api/hosts"), error => {
                assert.equal(error.status, 401);
                assert.equal(error.code, undefined);
                assert.equal(error.localSessionRejected, false);
                assert.equal((error.message + JSON.stringify(error)).includes("PRIVATE_DIAGNOSTIC_MARKER"), false);
                return error instanceof api.ApiError;
            });
        }
        for (const contentType of ["application/json", "text/html", ""]) {
            globalThis.fetch = async () => new Response('{"code":"LOCAL_API.UNAUTHORIZED"}', {
                status: 401, headers: contentType ? { "Content-Type": contentType } : {},
            });
            await assert.rejects(api.requestVoid("/api/hosts"), error =>
                error instanceof api.ApiError && error.code === undefined && !error.localSessionRejected);
        }
    });
});

test("问题正文支持分段 UTF-8 与精确八 KiB 边界", async () => {
    await withNative({}, async api => {
        const prefix = '{"code":"LOCAL_API.UNAUTHORIZED","detail":"';
        const suffix = '"}';
        const encoder = new TextEncoder();
        const body = encoder.encode(prefix + "中" + "x".repeat(8192 - encoder.encode(prefix + "中" + suffix).length) + suffix);
        assert.equal(body.length, 8192);
        let offset = 0;
        globalThis.fetch = async () => new Response(new ReadableStream({
            pull(controller) {
                if (offset === body.length) { controller.close(); return; }
                controller.enqueue(body.slice(offset, offset + 7));
                offset = Math.min(offset + 7, body.length);
            },
        }), { status: 401, headers: { "Content-Type": "Application/Problem+JSON; charset=utf-8" } });
        await assert.rejects(api.requestVoid("/api/hosts"), error =>
            error instanceof api.ApiError && error.code === "LOCAL_API.UNAUTHORIZED" && error.localSessionRejected);
    });
});

test("问题正文超限立即取消流，不保留已出现的错误码", async () => {
    await withNative({}, async api => {
        let cancelled = false;
        const bytes = new TextEncoder().encode('{"code":"LOCAL_API.UNAUTHORIZED","detail":"' + "x".repeat(8192));
        globalThis.fetch = async () => new Response(new ReadableStream({
            start(controller) { controller.enqueue(bytes); },
            cancel() { cancelled = true; },
        }), { status: 401, headers: { "Content-Type": "application/problem+json" } });
        await assert.rejects(api.requestVoid("/api/hosts"), error =>
            error instanceof api.ApiError && error.code === undefined && !error.localSessionRejected);
        assert.equal(cancelled, true);
    });
});

test("错误正文读取或 UTF-8 解码失败不覆盖 HTTP 失败", async () => {
    await withNative({}, async api => {
        for (const body of [new Uint8Array([0xff, 0xfe]), new ReadableStream({
            start(controller) { controller.error(new Error("PRIVATE_DIAGNOSTIC_MARKER")); },
        })]) {
            globalThis.fetch = async () => new Response(body, {
                status: 503, headers: { "Content-Type": "application/problem+json" },
            });
            await assert.rejects(api.requestVoid("/api/hosts"), error => {
                assert.ok(error instanceof api.ApiError);
                assert.equal(error.status, 503);
                assert.equal(error.code, undefined);
                assert.equal((error.message + JSON.stringify(error)).includes("PRIVATE_DIAGNOSTIC_MARKER"), false);
                return true;
            });
        }
    });
});

test("等待错误正文期间取消仍传播原始取消原因并清理认证头", async () => {
    await withNative({}, async api => {
        const controller = new AbortController();
        const reason = new Error("synthetic body cancellation");
        let notifyReading;
        let streamController;
        let headers;
        const reading = new Promise(resolve => { notifyReading = resolve; });
        globalThis.fetch = async (_url, options) => {
            headers = options.headers;
            options.signal.addEventListener("abort", () => streamController.error(options.signal.reason), { once: true });
            return new Response(new ReadableStream({
                start(value) { streamController = value; },
                pull() { notifyReading(); },
            }, { highWaterMark: 0 }), { status: 401, headers: { "Content-Type": "application/problem+json" } });
        };
        const pending = api.requestVoid("/api/hosts", { method: "POST", signal: controller.signal });
        const rejected = assert.rejects(pending, error => error === reason);
        await reading;
        controller.abort(reason);
        await rejected;
        assert.equal(headers.has("Authorization"), false);
        assert.equal(api.authorizationCalls(), 1);
    });
});
