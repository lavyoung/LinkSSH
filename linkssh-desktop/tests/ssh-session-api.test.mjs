import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

test("SSH 运行会话 API 契约", async (t) => {
    const server = await createServer({
        server: {middlewareMode: true, hmr: false},
        appType: "custom", logLevel: "silent"
    });
    const originalFetch = globalThis.fetch;
    try {
        const api = await server.ssrLoadModule("/src/features/execution/ssh-session.api.ts");
        const {ApiError} = await server.ssrLoadModule("/src/app/api/request.ts");
        const session = {sessionId: "runtime-session", status: "CONNECTED"};
        await t.test("连接只发送主机 ID，读取后端生成的运行会话", async () => {
            let calls = 0;
            globalThis.fetch = async (url, options) => {
                calls++;
                assert.ok(url.endsWith("/api/ssh-sessions"));
                assert.equal(options.method, "POST");
                assert.deepEqual(JSON.parse(options.body), {hostId: "host-a"});
                return Response.json(session, {status: 201});
            };
            assert.deepEqual(await api.connectSshSession("host-a"), session);
            assert.equal(calls, 1);
        });
        await t.test("查询编码运行会话 ID 并透传取消信号", async () => {
            const controller = new AbortController();
            globalThis.fetch = async (url, options) => {
                assert.ok(url.endsWith("/api/ssh-sessions/session%2F%3F%23"));
                assert.equal(options.signal, controller.signal);
                assert.equal(options.body, undefined);
                return Response.json(session);
            };
            assert.deepEqual(await api.getSshSession("session/?#", controller.signal), session);
            controller.abort();
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                return Response.json(session);
            };
            await assert.rejects(() => api.getSshSession("session/?#", controller.signal), {name: "AbortError"});
            assert.equal(calls, 0);
        });
        await t.test("断开只发送 DELETE，接受空 204，不解析 JSON", async () => {
            let calls = 0;
            globalThis.fetch = async (url, options) => {
                calls++;
                assert.ok(url.endsWith("/api/ssh-sessions/session%2F%3F%23"));
                assert.equal(options.method, "DELETE");
                assert.equal(options.body, undefined);
                const response = new Response(null, {status: 204});
                response.json = () => {
                    throw new Error("204 must not be parsed");
                };
                return response;
            };
            assert.equal(await api.disconnectSshSession("session/?#"), undefined);
            assert.equal(calls, 1);
        });
        await t.test("配置未完成和缺失会话保留安全稳定码，不重放连接", async () => {
            for (const [status, code, operation] of [
                [409, "EXECUTION.CONFIGURATION_REQUIRED", () => api.connectSshSession("host-a")],
                [404, "EXECUTION.SESSION_NOT_FOUND", () => api.getSshSession("missing")],
            ]) {
                let calls = 0;
                globalThis.fetch = async () => {
                    calls++;
                    return Response.json({code, detail: "SYNTHETIC_PRIVATE_DIAGNOSTIC_MARKER"},
                        {status, headers: {"Content-Type": "application/problem+json"}});
                };
                await assert.rejects(operation, error => {
                    assert.ok(error instanceof ApiError);
                    assert.equal(error.status, status);
                    assert.equal(error.code, code);
                    assert.equal(JSON.stringify(error).includes("SYNTHETIC_PRIVATE_DIAGNOSTIC_MARKER"), false);
                    return true;
                });
                assert.equal(calls, 1);
            }
        });
        await t.test("连接或断开结果未知时保留网络失败，不自动重试", async () => {
            const failure = new TypeError("synthetic network failure");
            for (const operation of [() => api.connectSshSession("host-a"), () => api.disconnectSshSession("session-a")]) {
                let calls = 0;
                globalThis.fetch = async () => {
                    calls++;
                    throw failure;
                };
                await assert.rejects(operation, error => error === failure);
                assert.equal(calls, 1);
            }
        });
    } finally {
        globalThis.fetch = originalFetch;
        await server.close();
    }
});
