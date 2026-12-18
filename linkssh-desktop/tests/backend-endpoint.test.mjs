import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

async function withEnvironment(options, action) {
    const previous = {
        window: Object.getOwnPropertyDescriptor(globalThis, "window"),
        isTauri: Object.getOwnPropertyDescriptor(globalThis, "isTauri"),
        fetch: globalThis.fetch,
    };
    let calls = 0;
    Object.defineProperty(globalThis, "isTauri", { configurable: true, value: options.native ?? true });
    Object.defineProperty(globalThis, "window", { configurable: true, value: {
        __TAURI_INTERNALS__: { invoke: async command => {
            if (command === "get_backend_authorization") return null;
            calls++;
            assert.equal(command, "get_backend_endpoint");
            return options.invoke();
        } },
    } });
    const server = await createServer({
        configFile: false,
        envFile: false,
        define: {
            "import.meta.env.DEV": String(options.dev ?? true),
            "import.meta.env.VITE_API_BASE_URL": JSON.stringify(options.developmentUrl ?? ""),
        },
        server: { middlewareMode: true, hmr: false },
        appType: "custom",
        logLevel: "silent",
    });
    try {
        const endpoint = await server.ssrLoadModule("/src/app/api/backend-endpoint.ts");
        const request = await server.ssrLoadModule("/src/app/api/request.ts");
        await action({ ...endpoint, ...request, calls: () => calls });
    } finally {
        await server.close();
        globalThis.fetch = previous.fetch;
        for (const name of ["window", "isTauri"]) {
            if (previous[name]) Object.defineProperty(globalThis, name, previous[name]);
            else delete globalThis[name];
        }
    }
}

test("桌面并发请求只查询一次地址且保留代理前缀，忽略开发覆盖", async () => {
    let deliver;
    await withEnvironment({
        developmentUrl: "https://ignored.example.invalid",
        invoke: () => new Promise(resolve => { deliver = resolve; }),
    }, async api => {
        const first = api.resolveApiUrl("/api/hosts");
        const second = api.resolveApiUrl("/api/sessions");
        assert.equal(api.calls(), 1);
        deliver({ baseUrl: "https://ssh.example.invalid/team/linkssh/" });
        assert.deepEqual(await Promise.all([first, second]), [
            "https://ssh.example.invalid/team/linkssh/api/hosts",
            "https://ssh.example.invalid/team/linkssh/api/sessions",
        ]);
    });
});

test("原生查询失败保留 cause 并缓存失败，不发送 HTTP 或回退", async () => {
    const original = new Error("synthetic diagnostic");
    await withEnvironment({ invoke: () => { throw original; }, developmentUrl: "https://ignored.example.invalid" }, async api => {
        globalThis.fetch = () => { throw new Error("must not send HTTP"); };
        let saved;
        await assert.rejects(api.requestJson("/api/hosts"), error => {
            assert.ok(error instanceof api.BackendEndpointError);
            assert.equal(error.cause, original);
            assert.equal(error.message, "Backend endpoint initialization failed");
            saved = error;
            return true;
        });
        await assert.rejects(api.requestJson("/api/hosts"), error => error === saved);
        assert.equal(api.calls(), 1);
    });
});

test("拒绝错误原生返回结构与不安全 URL", async () => {
    for (const reply of [null, {}, { baseUrl: 42 }, { baseUrl: "relative/path" },
        { baseUrl: "file:///tmp/config" }, { baseUrl: "https://user@ssh.example.invalid" },
        { baseUrl: "https://ssh.example.invalid?" }, { baseUrl: "https://ssh.example.invalid#" }]) {
        await withEnvironment({ invoke: () => reply }, async api => {
            await assert.rejects(api.resolveApiUrl("/api/hosts"), api.BackendEndpointError);
        });
    }
});

test("浏览器开发保留同源代理和显式服务前缀", async () => {
    await withEnvironment({ native: false }, async api => {
        assert.equal(await api.resolveApiUrl("/api/hosts"), "/api/hosts");
        assert.equal(api.calls(), 0);
    });
    await withEnvironment({ native: false, developmentUrl: "https://dev.example.invalid/prefix/" }, async api => {
        assert.equal(await api.resolveApiUrl("/api/hosts"), "https://dev.example.invalid/prefix/api/hosts");
    });
});

test("生产非 Tauri 环境不能回退开发服务", async () => {
    await withEnvironment({ native: false, dev: false, developmentUrl: "https://ignored.example.invalid" }, async api => {
        await assert.rejects(api.resolveApiUrl("/api/hosts"), api.BackendEndpointError);
        assert.equal(api.calls(), 0);
    });
});

test("API 路径校验先于原生地址查询", async () => {
    await withEnvironment({ invoke: () => ({ baseUrl: "https://ssh.example.invalid" }) }, async api => {
        for (const path of ["https://other.example.invalid/api", "//other.example.invalid", "/apix", "api/hosts"]) {
            await assert.rejects(api.resolveApiUrl(path), TypeError);
        }
        assert.equal(api.calls(), 0);
    });
});

test("取消的请求在地址查询前退出", async () => {
    await withEnvironment({ invoke: () => ({ baseUrl: "https://ssh.example.invalid" }) }, async api => {
        const controller = new AbortController();
        const reason = new Error("synthetic cancellation");
        controller.abort(reason);
        globalThis.fetch = () => { throw new Error("must not send HTTP"); };
        await assert.rejects(api.requestJson("/api/hosts", { signal: controller.signal }), error => error === reason);
        assert.equal(api.calls(), 0);
    });
});

test("等待地址期间取消只影响该请求，其他请求继续共用地址", async () => {
    let deliver;
    await withEnvironment({ invoke: () => new Promise(resolve => { deliver = resolve; }) }, async api => {
        let httpCalls = 0;
        globalThis.fetch = async (url, options) => {
            httpCalls++;
            assert.equal(url, "https://ssh.example.invalid/linkssh/api/hosts");
            assert.equal(options.headers.get("Accept"), "application/json");
            return Response.json([]);
        };
        const controller = new AbortController();
        const reason = new Error("synthetic cancellation");
        const cancelled = api.requestJson("/api/hosts", { signal: controller.signal });
        const remaining = api.requestJson("/api/hosts");
        controller.abort(reason);
        const rejected = assert.rejects(cancelled, error => error === reason);
        deliver({ baseUrl: "https://ssh.example.invalid/linkssh" });
        await rejected;
        assert.deepEqual(await remaining, []);
        assert.equal(httpCalls, 1);
        assert.equal(api.calls(), 1);
    });
});
