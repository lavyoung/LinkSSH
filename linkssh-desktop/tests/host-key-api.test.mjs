import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

test("主机公钥探测与明确确认的请求契约", async (t) => {
    const server = await createServer({
        server: {middlewareMode: true, hmr: false},
        appType: "custom",
        logLevel: "silent",
    });
    const originalFetch = globalThis.fetch;
    try {
        const api = await server.ssrLoadModule("/src/features/host/host-key.api.ts");
        const {ApiError} = await server.ssrLoadModule("/src/app/api/request.ts");
        const challenge = {
            hostId: "host/?#",
            confirmationId: "synthetic-confirmation-id",
            hostname: "example.invalid",
            port: 2222,
            username: "operator",
            keyAlgorithm: "ssh-ed25519",
            fingerprint: "SHA256:" + "A".repeat(43),
            expiresAt: "2026-12-14T10:05:00Z",
        };

        await t.test("探测只发送已保存主机标识，不附带凭据或确认信任", async () => {
            let calls = 0;
            globalThis.fetch = async (url, options) => {
                calls++;
                assert.ok(url.endsWith("/api/hosts/host%2F%3F%23/host-key/probe"));
                assert.equal(options.method, "POST");
                assert.equal(options.body, undefined);
                return Response.json(challenge);
            };
            assert.deepEqual(await api.probeHostKey(challenge.hostId), challenge);
            assert.equal(calls, 1);
        });

        await t.test("确认从同一结果取得标识，正文仅有 confirmationId，接受空 204", async () => {
            let calls = 0;
            globalThis.fetch = async (url, options) => {
                calls++;
                assert.ok(url.endsWith("/api/hosts/host%2F%3F%23/host-key/confirm"));
                assert.equal(options.method, "POST");
                assert.equal(options.headers.get("Content-Type"), "application/json");
                assert.deepEqual(JSON.parse(options.body), {confirmationId: challenge.confirmationId});
                const response = new Response(null, {status: 204});
                response.json = () => {
                    throw new Error("204 正文不应被解析");
                };
                return response;
            };
            assert.equal(await api.confirmHostKey(challenge), undefined);
            assert.equal(calls, 1);
        });

        await t.test("确认失败保留稳定码，不暴露后端详情或自动重试", async () => {
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                return Response.json({
                    code: "EXECUTION.HOST_KEY_CONFIRMATION_INVALID",
                    detail: "SYNTHETIC_PRIVATE_DIAGNOSTIC_MARKER",
                }, {status: 409, headers: {"Content-Type": "application/problem+json"}});
            };
            await assert.rejects(() => api.confirmHostKey(challenge), (error) => {
                assert.ok(error instanceof ApiError);
                assert.equal(error.status, 409);
                assert.equal(error.code, "EXECUTION.HOST_KEY_CONFIRMATION_INVALID");
                assert.equal(JSON.stringify(error).includes("SYNTHETIC_PRIVATE_DIAGNOSTIC_MARKER"), false);
                return true;
            });
            assert.equal(calls, 1);
        });

        await t.test("确认网络失败原样传播，不重放单次确认", async () => {
            const failure = new TypeError("synthetic network failure");
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                throw failure;
            };
            await assert.rejects(() => api.confirmHostKey(challenge), (error) => error === failure);
            assert.equal(calls, 1);
        });

        await t.test("传递取消信号，已取消请求不再发出", async () => {
            const controller = new AbortController();
            globalThis.fetch = async (_url, options) => {
                assert.equal(options.signal, controller.signal);
                return Response.json(challenge);
            };
            await api.probeHostKey(challenge.hostId, controller.signal);
            controller.abort();
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                return new Response(null, {status: 204});
            };
            await assert.rejects(() => api.confirmHostKey(challenge, controller.signal), {name: "AbortError"});
            assert.equal(calls, 0);
        });
    } finally {
        globalThis.fetch = originalFetch;
        await server.close();
    }
});
