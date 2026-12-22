import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

test("SSH 操作编排与未知结果处理", async (t) => {
    const server = await createServer({
        server: {middlewareMode: true, hmr: false},
        appType: "custom",
        logLevel: "silent"
    });
    const originalFetch = globalThis.fetch;
    try {
        const {useSshSessionOperations: operations} = await server.ssrLoadModule("/src/features/execution/ssh-session.operations.ts");
        const {useSshSessionStore: sessions} = await server.ssrLoadModule("/src/features/execution/ssh-session.store.ts");
        const {useLocalApiSessionStore: local} = await server.ssrLoadModule("/src/app/api/local-api-session.store.ts");
        const reset = () => {
            operations.setState({operationsByHost: {}});
            sessions.setState({sessionsByHost: {}});
        };
        const current = () => sessions.getState().sessionsByHost["host-a"];
        const operation = () => operations.getState().operationsByHost["host-a"];
        const register = () => sessions.getState().registerSession("host-a", {
            sessionId: "session-a",
            status: "CONNECTED"
        });
        const problem = (status, code) => Response.json({code, detail: "SYNTHETIC_DIAGNOSTIC_MARKER"},
            {status, headers: {"Content-Type": "application/problem+json"}});

        await t.test("同步防止重复连接，成功才登记运行会话", async () => {
            reset();
            let calls = 0, complete, started;
            const waiting = new Promise(resolve => {
                started = resolve;
            });
            globalThis.fetch = async () => {
                calls++;
                started();
                return new Promise(resolve => {
                    complete = resolve;
                });
            };
            const work = operations.getState().connect("host-a");
            await operations.getState().connect("host-a");
            assert.equal(operation().pending, true);
            assert.equal(current(), undefined);
            await waiting;
            assert.equal(calls, 1);
            complete(Response.json({sessionId: "session-a", status: "CONNECTED"}, {status: 201}));
            await work;
            assert.equal(current().statusVerified, true);
            assert.equal(current().session.sessionId, "session-a");
            await operations.getState().connect("host-a");
            assert.equal(calls, 1);
        });

        await t.test("连接结果未知时保留安全失败并阻止再次连接", async () => {
            reset();
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                throw new TypeError("SYNTHETIC_DIAGNOSTIC_MARKER");
            };
            await operations.getState().connect("host-a");
            assert.equal(operation().failure.outcomeUnknown, true);
            assert.equal(JSON.stringify(operation()).includes("SYNTHETIC_DIAGNOSTIC_MARKER"), false);
            await operations.getState().connect("host-a");
            await operations.getState().refresh("host-a");
            await operations.getState().disconnect("host-a");
            assert.equal(calls, 1);
        });

        await t.test("容量拒绝属于确定失败，不登记会话或自动重试，允许用户稍后手动连接", async () => {
            reset();
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                return problem(503, "EXECUTION.SESSION_BUSY");
            };
            await operations.getState().connect("host-a");
            assert.equal(calls, 1);
            assert.equal(current(), undefined);
            assert.equal(operation().failure.code, "EXECUTION.SESSION_BUSY");
            assert.equal(operation().failure.outcomeUnknown, false);
            globalThis.fetch = async () => {
                calls++;
                return Response.json({sessionId: "session-a", status: "CONNECTED"}, {status: 201});
            };
            await operations.getState().connect("host-a");
            assert.equal(calls, 2);
            assert.equal(current().session.sessionId, "session-a");
        });

        await t.test("明确拒绝不自动重试，用户修正后可显式重新请求", async () => {
            reset();
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                return problem(409, "EXECUTION.CONFIGURATION_REQUIRED");
            };
            await operations.getState().connect("host-a");
            assert.equal(calls, 1);
            assert.equal(operation().failure.outcomeUnknown, false);
            assert.equal(operation().failure.code, "EXECUTION.CONFIGURATION_REQUIRED");
            globalThis.fetch = async () => {
                calls++;
                return Response.json({sessionId: "session-a", status: "CONNECTED"});
            };
            await operations.getState().connect("host-a");
            assert.equal(calls, 2);
            assert.ok(current());
        });

        await t.test("断开失败保留标识，显式查询恢复状态确认", async () => {
            reset();
            register();
            globalThis.fetch = async () => {
                throw new TypeError("synthetic network failure");
            };
            await operations.getState().disconnect("host-a");
            assert.equal(current().session.sessionId, "session-a");
            assert.equal(current().statusVerified, false);
            assert.equal(operation().failure.outcomeUnknown, true);
            globalThis.fetch = async () => Response.json({sessionId: "session-a", status: "CONNECTED"});
            await operations.getState().refresh("host-a");
            assert.equal(current().statusVerified, true);
            assert.equal(operation().failure, undefined);
        });

        await t.test("断开 204 或明确已断开/不存在才清理会话", async () => {
            for (const outcome of ["delete", "missing", "closed"]) {
                reset();
                register();
                globalThis.fetch = async () => outcome === "delete" ? new Response(null, {status: 204})
                    : outcome === "missing" ? problem(404, "EXECUTION.SESSION_NOT_FOUND")
                        : Response.json({sessionId: "session-a", status: "DISCONNECTED"});
                await operations.getState()[outcome === "delete" ? "disconnect" : "refresh"]("host-a");
                assert.equal(current(), undefined);
                assert.equal(operation().failure, undefined);
            }
        });

        await t.test("其他 404 和响应标识错配都不能伪报会话不存在", async () => {
            for (const outcome of ["unrelated", "wrong-id"]) {
                reset();
                register();
                globalThis.fetch = async () => outcome === "unrelated" ? problem(404, "UNRELATED.NOT_FOUND")
                    : Response.json({sessionId: "other-session", status: "CONNECTED"});
                await operations.getState().refresh("host-a");
                assert.equal(current().session.sessionId, "session-a");
                assert.equal(current().statusVerified, false);
                assert.ok(operation().failure);
            }
        });

        await t.test("查询期间不并发断开，迟到旧结果不能清理新会话", async () => {
            reset();
            register();
            let calls = 0, complete, started;
            const waiting = new Promise(resolve => {
                started = resolve;
            });
            globalThis.fetch = async () => {
                calls++;
                started();
                return new Promise(resolve => {
                    complete = resolve;
                });
            };
            const work = operations.getState().refresh("host-a");
            await operations.getState().disconnect("host-a");
            await waiting;
            assert.equal(calls, 1);
            sessions.getState().registerSession("host-a", {sessionId: "new-session", status: "CONNECTED"});
            complete(Response.json({sessionId: "session-a", status: "DISCONNECTED"}));
            await work;
            assert.equal(current().session.sessionId, "new-session");
        });

        await t.test("不同主机的连接结果分别归属，不互相覆盖", async () => {
            reset();
            globalThis.fetch = async (_url, options) => Response.json({
                sessionId: `${JSON.parse(options.body).hostId}-session`, status: "CONNECTED",
            });
            await Promise.all([operations.getState().connect("host-a"), operations.getState().connect("host-b")]);
            assert.equal(current().session.sessionId, "host-a-session");
            assert.equal(sessions.getState().sessionsByHost["host-b"].session.sessionId, "host-b-session");
        });

        await t.test("非 CONNECTED 的连接响应不登记为已连接", async () => {
            reset();
            globalThis.fetch = async () => Response.json({sessionId: "session-a", status: "CONNECTING"});
            await operations.getState().connect("host-a");
            assert.equal(current(), undefined);
            assert.equal(operation().failure.outcomeUnknown, true);
        });

        await t.test("认证失败、密钥不符和凭据不可用均不登记会话或自动重试", async () => {
            for (const [status, code] of [[422, "EXECUTION.AUTHENTICATION_FAILED"],
                [409, "EXECUTION.HOST_KEY_MISMATCH"], [409, "EXECUTION.CREDENTIAL_UNAVAILABLE"]]) {
                reset();
                let calls = 0;
                globalThis.fetch = async () => {
                    calls++;
                    return problem(status, code);
                };
                await operations.getState().connect("host-a");
                assert.equal(calls, 1);
                assert.equal(current(), undefined);
                assert.deepEqual(operation().failure, {code, outcomeUnknown: false});
                assert.equal(JSON.stringify(operation()).includes("SYNTHETIC_DIAGNOSTIC_MARKER"), false);
            }
        });

        await t.test("本地会话失效时在网络前拒绝，不伪报未知服务端写入", async () => {
            reset();
            local.getState().reject();
            let calls = 0;
            globalThis.fetch = async () => {
                calls++;
                throw new Error("Should not be called");
            };
            await operations.getState().connect("host-a");
            assert.equal(calls, 0);
            assert.equal(operation().failure.outcomeUnknown, false);
            assert.equal(current(), undefined);
        });
    } finally {
        globalThis.fetch = originalFetch;
        await server.close();
    }
});
