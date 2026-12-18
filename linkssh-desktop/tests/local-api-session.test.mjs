import assert from "node:assert/strict";
import test from "node:test";
import {createServer} from "vite";

async function withSession(action) {
    const server = await createServer({
        configFile: false, envFile: false,
        server: {middlewareMode: true, hmr: false},
        appType: "custom", logLevel: "silent",
    });
    try {
        const session = await server.ssrLoadModule("/src/app/api/local-api-session.store.ts");
        await action(session, server);
    } finally {
        await server.close();
    }
}

test("尚未观察到认证拒绝时允许请求，重复导入共享同一状态", async () => {
    await withSession(async (session, server) => {
        const again = await server.ssrLoadModule("/src/app/api/local-api-session.store.ts");
        assert.equal(session.useLocalApiSessionStore, again.useLocalApiSessionStore);
        assert.equal(session.useLocalApiSessionStore.getState().rejected, false);
        assert.doesNotThrow(() => session.assertLocalApiSessionUsable());
    });
});

test("拒绝后持续阻止请求，重复标记不重复通知订阅者", async () => {
    await withSession(session => {
        const store = session.useLocalApiSessionStore;
        let notifications = 0;
        const unsubscribe = store.subscribe(() => { notifications++; });
        try {
            store.getState().reject();
            store.getState().reject();
            store.getState().reject();
            assert.equal(notifications, 1);
            assert.equal(store.getState().rejected, true);
            for (let index = 0; index < 3; index++) {
                assert.throws(() => session.assertLocalApiSessionUsable(), error => {
                    assert.ok(error instanceof session.LocalApiSessionRejectedError);
                    assert.equal("status" in error, false, "Client-side rejection must not invent an HTTP status");
                    assert.equal(error.cause, undefined);
                    return true;
                });
            }
            assert.equal(store.getState().rejected, true);
        } finally {
            unsubscribe();
        }
    });
});

test("新的模块实例不继承旧实例的拒绝状态", async () => {
    await withSession(async previous => {
        previous.useLocalApiSessionStore.getState().reject();
        await withSession(current => {
            assert.notEqual(previous.useLocalApiSessionStore, current.useLocalApiSessionStore);
            assert.equal(current.useLocalApiSessionStore.getState().rejected, false);
            assert.doesNotThrow(() => current.assertLocalApiSessionUsable());
        });
        assert.equal(previous.useLocalApiSessionStore.getState().rejected, true);
    });
});
