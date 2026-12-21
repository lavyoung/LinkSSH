import assert from "node:assert/strict";
import test from "node:test";
import {readFileSync} from "node:fs";
import {createRequire} from "node:module";
import {createElement} from "react";
import {renderToStaticMarkup} from "react-dom/server";
import {createInstance} from "i18next";
import {I18nextProvider} from "react-i18next";
import ts from "typescript";
import {createServer} from "vite";

const require = createRequire(import.meta.url);
const dialogSource = readFileSync(new URL("../src/features/host/HostDeletionDialog.tsx", import.meta.url), "utf8");
const dialogCode = ts.transpileModule(dialogSource, {
    compilerOptions: {
        module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true,
    }
}).outputText;

/** 手动驱动组件回调和生命周期；真实业务依赖保留，仅替换 React Hook 与原生 dialog。 */
function mountDialog(dependencies, messages, host) {
    let cursor = 0, initialized = false, tree;
    const slots = [], effects = [], cleanups = [], closes = [];
    const hooks = {
        useId: () => `test-id-${cursor++}`,
        useRef: value => {
            const position = cursor++;
            slots[position] ??= {current: value};
            return slots[position];
        },
        useState: value => {
            const position = cursor++;
            if (!(position in slots)) slots[position] = value;
            return [slots[position], next => {
                slots[position] = next;
            }];
        },
        useEffect: effect => {
            cursor++;
            if (!initialized) effects.push(effect);
        },
    };
    const module = {exports: {}};
    // 只执行本仓库的受信任 TSX 源文件，测试不读取或执行远程代码。
    new Function("require", "module", "exports", dialogCode)(id => {
        if (id === "react") return hooks;
        if (id === "react-i18next") return {useTranslation: () => ({t: key => key.split(".").reduce((node, part) => node[part], messages)})};
        if (id === "../execution/ssh-session.store") return {
            ...dependencies[id],
            useHostSshSession: hostId => dependencies[id].useSshSessionStore.getState().sessionsByHost[hostId],
        };
        if (id === "../execution/ssh-session.operations") return {
            ...dependencies[id], useSshSessionOperations: Object.assign(
                select => select(dependencies[id].useSshSessionOperations.getState()),
                {getState: dependencies[id].useSshSessionOperations.getState},
            ),
        };
        if (id === "../../app/api/local-api-session.store") return {
            ...dependencies[id], useLocalApiSessionStore: Object.assign(
                select => select(dependencies[id].useLocalApiSessionStore.getState()),
                {getState: dependencies[id].useLocalApiSessionStore.getState},
            ),
        };
        return dependencies[id] ?? require(id);
    }, module, module.exports);
    const native = {
        open: false, showModal() {
            this.open = true;
        }, close() {
            this.open = false;
        }
    };

    function elements(node, type) {
        if (!node || typeof node !== "object") return [];
        return [...(node.type === type ? [node] : []),
            ...[node.props?.children].flat(Infinity).flatMap(child => elements(child, type))];
    }

    function render() {
        cursor = 0;
        tree = module.exports.HostDeletionDialog({host, onClose: refresh => closes.push(refresh)});
        tree.props.ref.current = native;
        if (!initialized) {
            for (const effect of effects) {
                const cleanup = effect();
                if (cleanup) cleanups.push(cleanup);
            }
            initialized = true;
        }
        return renderToStaticMarkup(tree);
    }

    render();
    return {
        render, closes, native,
        submit: () => elements(tree, "form")[0].props.onSubmit({
            preventDefault() {
            }
        }),
        close: () => elements(tree, "button")[0].props.onClick(),
        escape: () => tree.props.onCancel({
            preventDefault() {
            }
        }),
        buttons: () => elements(tree, "button"),
        unmount: () => cleanups.forEach(cleanup => cleanup()),
    };
}

test("主机删除确认、单次提交与侧栏装配", async (t) => {
    const server = await createServer({
        configFile: false, envFile: false,
        server: {middlewareMode: true, hmr: false}, appType: "custom", logLevel: "silent"
    });
    const originalFetch = globalThis.fetch;
    try {
        const load = name => server.ssrLoadModule(`/src/${name}`);
        const dependencies = {
            "../../app/api/request": await load("app/api/request.ts"),
            "../../app/api/local-api-session.store": await load("app/api/local-api-session.store.ts"),
            "../execution/ssh-session.operations": await load("features/execution/ssh-session.operations.ts"),
            "../execution/ssh-session.store": await load("features/execution/ssh-session.store.ts"),
            "./host.api": await load("features/host/host.api.ts"),
        };
        const sessions = dependencies["../execution/ssh-session.store"].useSshSessionStore;
        const operations = dependencies["../execution/ssh-session.operations"].useSshSessionOperations;
        const local = dependencies["../../app/api/local-api-session.store"].useLocalApiSessionStore;
        const {useHostSelectionStore: hosts} = await load("features/host/host.store.ts");
        const {HostDeletionDialog} = await load("features/host/HostDeletionDialog.tsx");
        const {HostSidebar} = await load("features/host/HostSidebar.tsx");
        const target = {id: "host-a", name: "Sample Host A", address: "example.invalid:22", username: "operator"};
        const connected = {
            session: {sessionId: "INTERNAL_SESSION_NOT_FOR_DISPLAY", status: "CONNECTED"},
            statusVerified: true
        };
        const tick = () => new Promise(resolve => setImmediate(resolve));
        let calls, complete, requestUrl, requestOptions;

        function reset(seed = {}) {
            sessions.setState({sessionsByHost: {[target.id]: seed.tracked}});
            operations.setState({operationsByHost: {[target.id]: seed.operation}});
            local.setState({rejected: seed.rejected ?? false});
            calls = 0;
            globalThis.fetch = (url, options) => {
                calls++;
                requestUrl = url;
                requestOptions = options;
                return new Promise(resolve => {
                    complete = resolve;
                });
            };
        }

        for (const language of ["zh-CN", "en-US"]) {
            const messages = (await load(`app/i18n/locales/${language}.ts`)).default;
            const i18n = createInstance();
            await i18n.init({
                lng: language,
                resources: {[language]: {translation: messages}},
                interpolation: {escapeValue: false}
            });
            const render = (Component, props) => renderToStaticMarkup(createElement(I18nextProvider, {i18n}, createElement(Component, props)));

            await t.test(`${language}: 真实弹窗展示目标及凭据保留说明，侧栏包含删除入口`, () => {
                reset();
                hosts.setState({hosts: [target], selectedHostId: target.id, loadState: {status: "ready"}});
                // SSR 读取初始快照，仅在测试内同步，不等同于浏览器订阅更新。
                for (const store of [sessions, operations, local, hosts]) Object.assign(store.getInitialState(), store.getState());
                const html = render(HostDeletionDialog, {
                    host: target, onClose() {
                        throw new Error("Rendering must not delete");
                    }
                });
                for (const text of [target.name, target.address, target.username, messages.hostDelete.retentionNotice]) assert.ok(html.includes(text));
                assert.equal(html.includes(target.id), false);
                assert.ok(html.includes('autofocus=""'));
                assert.ok(render(HostSidebar).includes(messages.hostDelete.action));
                assert.equal(calls, 0);
            });

            for (const seed of [{tracked: connected}, {tracked: {...connected, statusVerified: false}},
                {operation: {kind: "connect", pending: true}},
                {operation: {kind: "connect", pending: false, failure: {outcomeUnknown: true}}}, {rejected: true}]) {
                await t.test(`${language}: 会话工作或认证失效阻止删除 ${JSON.stringify(seed)}`, () => {
                    reset(seed);
                    const dialog = mountDialog(dependencies, messages, target);
                    try {
                        assert.equal(dialog.buttons()[1].props.disabled, true);
                        dialog.submit();
                        assert.equal(calls, 0);
                        dialog.close();
                        assert.deepEqual(dialog.closes, [false]);
                    } finally {
                        dialog.unmount();
                    }
                });
            }

            await t.test(`${language}: 提交去重、期间禁止关闭，成功通知刷新且保留其他会话`, async () => {
                reset();
                sessions.getState().registerSession("other-host", connected.session);
                const before = sessions.getState().sessionsByHost;
                const dialog = mountDialog(dependencies, messages, target);
                try {
                    dialog.submit();
                    dialog.submit();
                    await tick();
                    dialog.render();
                    dialog.close();
                    dialog.escape();
                    assert.equal(calls, 1);
                    assert.equal(requestOptions.method, "DELETE");
                    assert.ok(requestUrl.endsWith(`/api/hosts/${target.id}`));
                    assert.equal(requestOptions.body, undefined);
                    assert.deepEqual(dialog.closes, []);
                    assert.ok(dialog.buttons().every(button => button.props.disabled));
                    complete(new Response(null, {status: 204}));
                    await tick();
                    assert.deepEqual(dialog.closes, [true]);
                    assert.equal(sessions.getState().sessionsByHost, before);
                } finally {
                    dialog.unmount();
                }
            });

            for (const code of ["HOST.NOT_FOUND", "UNRELATED.NOT_FOUND", undefined]) {
                await t.test(`${language}: 404 只接受准确业务码，其他失败禁止重放 ${code}`, async () => {
                    reset();
                    const dialog = mountDialog(dependencies, messages, target);
                    try {
                        dialog.submit();
                        await tick();
                        complete(Response.json({code, detail: "SYNTHETIC_DIAGNOSTIC_MARKER"},
                            {status: code ? 404 : 503, headers: {"Content-Type": "application/problem+json"}}));
                        await tick();
                        if (code === "HOST.NOT_FOUND") assert.deepEqual(dialog.closes, [true]);
                        else {
                            const html = dialog.render();
                            assert.ok(html.includes(messages.hostDelete.failed));
                            assert.equal(html.includes("SYNTHETIC_DIAGNOSTIC_MARKER"), false);
                            assert.equal(dialog.buttons()[1].props.disabled, true);
                            dialog.submit();
                            await tick();
                            assert.equal(calls, 1);
                            dialog.close();
                            assert.deepEqual(dialog.closes, [true]);
                        }
                    } finally {
                        dialog.unmount();
                    }
                });
            }

            await t.test(`${language}: 点击前再次检查最新会话和认证状态`, () => {
                for (const changed of ["session", "authentication"]) {
                    reset();
                    const dialog = mountDialog(dependencies, messages, target);
                    try {
                        if (changed === "session") sessions.getState().registerSession(target.id, connected.session);
                        else local.getState().reject();
                        dialog.submit();
                        assert.equal(calls, 0);
                    } finally {
                        dialog.unmount();
                    }
                }
            });

            await t.test(`${language}: 网络失败不回显异常且必须关闭刷新`, async () => {
                reset();
                globalThis.fetch = async () => {
                    calls++;
                    throw new TypeError("SYNTHETIC_DIAGNOSTIC_MARKER");
                };
                const dialog = mountDialog(dependencies, messages, target);
                try {
                    dialog.submit();
                    await tick();
                    const html = dialog.render();
                    assert.ok(html.includes(messages.hostDelete.failed));
                    assert.equal(html.includes("SYNTHETIC_DIAGNOSTIC_MARKER"), false);
                    dialog.submit();
                    await tick();
                    assert.equal(calls, 1);
                    dialog.close();
                    assert.deepEqual(dialog.closes, [true]);
                } finally {
                    dialog.unmount();
                }
            });

            await t.test(`${language}: 卸载不取消已提交删除，也不向旧视图回调`, async () => {
                reset();
                const dialog = mountDialog(dependencies, messages, target);
                dialog.submit();
                await tick();
                dialog.unmount();
                complete(new Response(null, {status: 204}));
                await tick();
                assert.deepEqual(dialog.closes, []);
                assert.equal(calls, 1);
            });
        }
    } finally {
        globalThis.fetch = originalFetch;
        await server.close();
    }
});
