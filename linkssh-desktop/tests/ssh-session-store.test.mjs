import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

test("SSH 会话快照与迟到结果隔离", async (t) => {
    const server = await createServer({
        configFile: false, envFile: false,
        server: {middlewareMode: true, hmr: false}, appType: "custom", logLevel: "silent"
    });
    try {
        const {useSshSessionStore: store} = await server.ssrLoadModule("/src/features/execution/ssh-session.store.ts");
        const reset = () => store.setState({sessionsByHost: {}});
        await t.test("保存独立协议快照，调用方修改不影响 Store", () => {
            reset();
            const response = {sessionId: "session-a", status: "CONNECTED", ignored: "not stored"};
            store.getState().registerSession("host-a", response);
            response.status = "FAILED";
            assert.deepEqual(store.getState().sessionsByHost["host-a"], {
                session: {sessionId: "session-a", status: "CONNECTED"}, statusVerified: true,
            });
        });
        await t.test("状态待核对时保留会话标识，重复标记不重复通知", () => {
            reset();
            store.getState().registerSession("host-a", {sessionId: "session-a", status: "CONNECTED"});
            let events = 0;
            const unsubscribe = store.subscribe(() => events++);
            try {
                store.getState().markUnverified("host-a", "session-a");
                store.getState().markUnverified("host-a", "session-a");
                assert.deepEqual(store.getState().sessionsByHost["host-a"], {
                    session: {sessionId: "session-a", status: "CONNECTED"}, statusVerified: false,
                });
                assert.equal(events, 1);
            } finally {
                unsubscribe();
            }
        });
        await t.test("正确会话查询恢复已核对状态，不影响其他主机", () => {
            reset();
            store.getState().registerSession("host-a", {sessionId: "session-a", status: "CONNECTED"});
            store.getState().registerSession("host-b", {sessionId: "session-b", status: "CONNECTED"});
            const beforeB = store.getState().sessionsByHost["host-b"];
            store.getState().markUnverified("host-a", "session-a");
            store.getState().updateSession("host-a", {sessionId: "session-a", status: "DISCONNECTING"});
            assert.equal(store.getState().sessionsByHost["host-a"].statusVerified, true);
            assert.equal(store.getState().sessionsByHost["host-a"].session.status, "DISCONNECTING");
            assert.equal(store.getState().sessionsByHost["host-b"], beforeB);
        });
        await t.test("旧会话更新、标记和移除均不能影响新记录", () => {
            reset();
            store.getState().registerSession("host-a", {sessionId: "old-session", status: "CONNECTED"});
            store.getState().registerSession("host-a", {sessionId: "new-session", status: "CONNECTED"});
            const before = store.getState();
            store.getState().updateSession("host-a", {sessionId: "old-session", status: "DISCONNECTED"});
            store.getState().markUnverified("host-a", "old-session");
            store.getState().removeSession("host-a", "old-session");
            assert.equal(store.getState(), before);
        });
        await t.test("移除需匹配标识，缺失记录操作不创建假会话", () => {
            reset();
            store.getState().registerSession("host-a", {sessionId: "session-a", status: "CONNECTED"});
            store.getState().removeSession("host-a", "session-a");
            const empty = store.getState();
            store.getState().markUnverified("missing", "session-a");
            store.getState().updateSession("missing", {sessionId: "session-a", status: "CONNECTED"});
            store.getState().removeSession("missing", "session-a");
            assert.equal(store.getState(), empty);
            assert.deepEqual(store.getState().sessionsByHost, {});
        });
    } finally {
        await server.close();
    }
});
