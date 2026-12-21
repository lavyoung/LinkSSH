import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

// Vite 负责解析项目已有的 TS 和 import.meta.env，不引入额外测试框架。
test("主机列表请求、选择与失败恢复", async (t) => {
    const server = await createServer({
        server: { middlewareMode: true, hmr: false },
        appType: "custom",
        logLevel: "silent",
    });
    const originalFetch = globalThis.fetch;

    try {
        const { useHostSelectionStore: store } = await server.ssrLoadModule(
            "/src/features/host/host.store.ts",
        );
        const host = (id, hostname = "example.invalid") => ({
            hostId: id,
            displayName: `主机 ${id}`,
            hostname,
            port: 22,
            username: "operator",
            credentialConfigured: false,
            hostKeyTrusted: false,
        });
        const respond = (hosts) => {
            globalThis.fetch = async () => Response.json(hosts);
        };
        const reset = () => store.setState({
            hosts: [],
            selectedHostId: "",
            loadState: { status: "idle" },
        });

        await t.test("并发加载只发起一次请求，空响应保持无选择", async () => {
            reset();
            let calls = 0;
            let complete;
            let notifyStarted;
            const started = new Promise(resolve => { notifyStarted = resolve; });
            globalThis.fetch = () => {
                calls++;
                notifyStarted();
                return new Promise((resolve) => { complete = resolve; });
            };

            const pending = store.getState().loadHosts();
            await store.getState().loadHosts();
            await started;
            assert.equal(calls, 1);
            assert.equal(store.getState().loadState.status, "loading");
            complete(Response.json([]));
            await pending;
            assert.deepEqual(store.getState().hosts, []);
            assert.equal(store.getState().selectedHostId, "");
            assert.equal(store.getState().loadState.status, "ready");
        });

        await t.test("刷新保留有效选择，删除后重选，配置不代表已连接", async () => {
            reset();
            respond([host("a"), host("b", "2001:db8::1")]);
            await store.getState().loadHosts();
            assert.equal(store.getState().selectedHostId, "a");
            assert.equal(store.getState().hosts[1].address, "[2001:db8::1]:22");
            assert.ok(store.getState().hosts.every((item) => !("sessionId" in item)));
            assert.equal("credentialReference" in store.getState().hosts[0], false);

            store.getState().selectHost("b");
            store.getState().selectHost("missing");
            assert.equal(store.getState().selectedHostId, "b");
            await store.getState().loadHosts();
            assert.equal(store.getState().selectedHostId, "b");

            respond([host("a")]);
            await store.getState().loadHosts();
            assert.equal(store.getState().selectedHostId, "a");
            respond([]);
            await store.getState().loadHosts();
            assert.equal(store.getState().selectedHostId, "");
        });

        await t.test("HTTP 与网络失败保留列表，不暴露异常正文，后续刷新可恢复", async () => {
            reset();
            respond([host("a")]);
            await store.getState().loadHosts();
            const previousHosts = store.getState().hosts;
            globalThis.fetch = async () => new Response("PRIVATE_DIAGNOSTIC_MARKER", {
                status: 503,
            });
            await store.getState().loadHosts();
            assert.equal(store.getState().hosts, previousHosts);
            assert.equal(store.getState().selectedHostId, "a");
            assert.deepEqual(store.getState().loadState, { status: "error", httpStatus: 503 });

            globalThis.fetch = async () => { throw new Error("PRIVATE_DIAGNOSTIC_MARKER"); };
            await store.getState().loadHosts();
            assert.equal(store.getState().hosts, previousHosts);
            assert.equal(store.getState().loadState.status, "error");
            assert.equal(store.getState().loadState.httpStatus, undefined);
            assert.equal(JSON.stringify(store.getState()).includes("PRIVATE_DIAGNOSTIC_MARKER"), false);

            respond([host("b")]);
            await store.getState().loadHosts();
            assert.equal(store.getState().loadState.status, "ready");
            assert.equal(store.getState().selectedHostId, "b");
        });
        await t.test("刷新配置不覆盖或清理 Execution 已知运行会话", async () => {
            const {useSshSessionStore: sessions} = await server.ssrLoadModule(
                "/src/features/execution/ssh-session.store.ts",
            );
            reset();
            sessions.getState().registerSession("a", {sessionId: "session-a", status: "CONNECTED"});
            const snapshot = sessions.getState().sessionsByHost;
            respond([host("a")]);
            await store.getState().loadHosts();
            respond([]);
            await store.getState().loadHosts();
            assert.equal(sessions.getState().sessionsByHost, snapshot);
            assert.equal(sessions.getState().sessionsByHost.a.session.sessionId, "session-a");
        });
    } finally {
        globalThis.fetch = originalFetch;
        await server.close();
    }
});
