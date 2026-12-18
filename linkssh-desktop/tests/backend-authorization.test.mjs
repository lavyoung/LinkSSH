import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

// 仅使用模拟材料，断言不输出认证正文。
const syntheticHeader = () => "Bearer " + "35".repeat(32);

async function withNative(options, action) {
    const previous = {
        window: Object.getOwnPropertyDescriptor(globalThis, "window"),
        isTauri: Object.getOwnPropertyDescriptor(globalThis, "isTauri"),
        fetch: globalThis.fetch,
    };
    let authorizationCalls = 0;
    Object.defineProperty(globalThis, "isTauri", { configurable: true, value: true });
    Object.defineProperty(globalThis, "window", { configurable: true, value: {
        __TAURI_INTERNALS__: { invoke: async command => {
            if (command === "get_backend_endpoint") return { baseUrl: options.baseUrl ?? "http://127.0.0.1:49152" };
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
        await action({ ...auth, ...request, authorizationCalls: () => authorizationCalls });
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
