import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

test("显式保存主机密码的请求边界", async (t) => {
    const server = await createServer({
        server: {middlewareMode: true, hmr: false}, appType: "custom", logLevel: "silent",
    });
    const originalFetch = globalThis.fetch;
    try {
        const {configureHostPassword} = await server.ssrLoadModule("/src/features/host/credential.api.ts");
        const {ApiError} = await server.ssrLoadModule("/src/app/api/request.ts");
        const target = Object.freeze({
            hostId: "host/?#", hostname: "example.invalid", port: 2222,
            username: "operator", displayName: "not in body", credentialConfigured: false, hostKeyTrusted: true
        });
        // Publicly known synthetic input, never an actual SSH credential.
        const synthetic = " SYNTHETIC_TEST_MARKER ";

        await t.test("明确列出四个正文字段，保留空白，编码路径且接受空 204", async () => {
            let calls = 0;
            globalThis.fetch = async (url, options) => {
                calls++;
                assert.ok(url.endsWith("/api/hosts/host%2F%3F%23/credential/password"));
                assert.equal(options.method, "POST");
                assert.equal(options.headers.get("Content-Type"), "application/json");
                assert.deepEqual(JSON.parse(options.body), {
                    hostname: target.hostname, port: target.port,
                    username: target.username, password: synthetic
                });
                const response = new Response(null, {status: 204});
                response.json = () => {
                    throw new Error("204 must not be parsed");
                };
                return response;
            };
            assert.equal(await configureHostPassword(target, synthetic), undefined);
            assert.equal(calls, 1);
            assert.equal(target.credentialConfigured, false);
        });

        await t.test("保留空密码的既有协议语义，不擅自替换或填充", async () => {
            globalThis.fetch = async (_url, options) => {
                assert.equal(JSON.parse(options.body).password, "");
                return new Response(null, {status: 204});
            };
            await configureHostPassword(target, "");
        });

        await t.test("HTTP 失败只保留稳定码，不持有秘密正文或后端详情", async () => {
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                return Response.json({
                    code: "EXECUTION.CREDENTIAL_ALREADY_CONFIGURED",
                    detail: synthetic
                }, {status: 409, headers: {"Content-Type": "application/problem+json"}});
            };
            await assert.rejects(() => configureHostPassword(target, synthetic), error => {
                assert.ok(error instanceof ApiError);
                assert.equal(error.status, 409);
                assert.equal(error.code, "EXECUTION.CREDENTIAL_ALREADY_CONFIGURED");
                assert.equal(JSON.stringify(error).includes(synthetic), false);
                assert.equal(error.message.includes(synthetic), false);
                return true;
            });
            assert.equal(calls, 1);
        });

        await t.test("保存结果未知时传播网络异常且不自动重试", async () => {
            let calls = 0;
            const failure = new TypeError("synthetic network failure");
            globalThis.fetch = async () => {
                calls++;
                throw failure;
            };
            await assert.rejects(() => configureHostPassword(target, synthetic), error => error === failure);
            assert.equal(calls, 1);
        });
    } finally {
        globalThis.fetch = originalFetch;
        await server.close();
    }
});
