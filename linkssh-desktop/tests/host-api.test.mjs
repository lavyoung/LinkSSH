import assert from "node:assert/strict";
import test from "node:test";
import { createServer } from "vite";

test("主机写接口与 HTTP 响应处理", async (t) => {
    const server = await createServer({
        server: { middlewareMode: true, hmr: false },
        appType: "custom",
        logLevel: "silent",
    });
    const originalFetch = globalThis.fetch;

    try {
        const api = await server.ssrLoadModule("/src/features/host/host.api.ts");
        const { ApiError, requestJson } = await server.ssrLoadModule(
            "/src/app/api/request.ts",
        );
        const configuration = {
            displayName: "开发主机",
            hostname: "example.invalid",
            port: 2222,
            username: "operator",
            credentialReference: "00000000-0000-0000-0000-000000000001",
            expectedHostKeyFingerprint: `SHA256:${"A".repeat(43)}`,
        };

        await t.test("创建发送完整 JSON 配置并读取 201 标识", async () => {
            let calls = 0;
            globalThis.fetch = async (url, options) => {
                calls++;
                assert.ok(url.endsWith("/api/hosts"));
                assert.equal(options.method, "POST");
                assert.equal(options.headers.get("Accept"), "application/json");
                assert.equal(options.headers.get("Content-Type"), "application/json");
                assert.deepEqual(JSON.parse(options.body), configuration);
                return Response.json({ hostId: "new-host" }, { status: 201 });
            };
            assert.deepEqual(await api.createHost(configuration), { hostId: "new-host" });
            assert.equal(calls, 1);
        });

        await t.test("更新和删除接受无正文 204，路径标识经过编码", async () => {
            for (const method of ["PUT", "DELETE"]) {
                let calls = 0;
                globalThis.fetch = async (url, options) => {
                    calls++;
                    assert.ok(url.endsWith("/api/hosts/host%2F%3F%23"));
                    assert.equal(options.method, method);
                    if (method === "PUT") {
                        assert.equal(options.headers.get("Content-Type"), "application/json");
                        assert.deepEqual(JSON.parse(options.body), configuration);
                    } else {
                        assert.equal(options.body, undefined);
                    }
                    const response = new Response(null, { status: 204 });
                    response.json = () => { throw new Error("204 正文不应被解析"); };
                    return response;
                };
                const result = method === "PUT"
                    ? await api.updateHost("host/?#", configuration)
                    : await api.deleteHost("host/?#");
                assert.equal(result, undefined);
                assert.equal(calls, 1);
            }
        });

        await t.test("写请求保留失败状态但不暴露后端异常正文", async () => {
            for (const [status, operation] of [
                [400, () => api.createHost(configuration)],
                [404, () => api.updateHost("missing", configuration)],
                [503, () => api.deleteHost("missing")],
            ]) {
                let calls = 0;
                globalThis.fetch = async () => {
                    calls++;
                    return Response.json({ detail: "PRIVATE_DIAGNOSTIC_MARKER" }, { status });
                };
                await assert.rejects(operation, (error) => {
                    assert.ok(error instanceof ApiError);
                    assert.equal(error.status, status);
                    assert.equal(error.message.includes("PRIVATE_DIAGNOSTIC_MARKER"), false);
                    assert.equal(JSON.stringify(error).includes("PRIVATE_DIAGNOSTIC_MARKER"), false);
                    return true;
                });
                assert.equal(calls, 1);
            }
        });

        await t.test("写入结果未知时传播网络异常，不自动重试", async () => {
            const failure = new TypeError("Simulated network failure");
            let calls = 0;
            globalThis.fetch = async () => { calls++; throw failure; };
            await assert.rejects(() => api.createHost(configuration), (error) => error === failure);
            assert.equal(calls, 1);
        });

        await t.test("共享请求保留取消信号与自定义头，JSON 解析错误继续传播", async () => {
            const controller = new AbortController();
            globalThis.fetch = async (_url, options) => {
                assert.equal(options.signal, controller.signal);
                assert.equal(options.headers.get("X-Request-Id"), "test-request");
                assert.equal(options.headers.get("Accept"), "application/json");
                return new Response("invalid-json");
            };
            await assert.rejects(
                () => requestJson("/api/hosts", {
                    signal: controller.signal,
                    headers: { "X-Request-Id": "test-request" },
                }),
                SyntaxError,
            );

            controller.abort();
            globalThis.fetch = async (_url, options) => {
                options.signal.throwIfAborted();
                throw new Error("不应执行到此处");
            };
            await assert.rejects(
                () => api.getHosts(controller.signal),
                (error) => error.name === "AbortError",
            );
        });
    } finally {
        globalThis.fetch = originalFetch;
        await server.close();
    }
});
