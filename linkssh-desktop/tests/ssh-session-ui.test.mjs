import assert from "node:assert/strict";
import test from "node:test";
import {createElement} from "react";
import {renderToStaticMarkup} from "react-dom/server";
import {createInstance} from "i18next";
import {I18nextProvider} from "react-i18next";
import {createServer} from "vite";

test("SSH 会话按钮及跨视图状态装配", async (t) => {
    const server = await createServer({
        configFile: false, envFile: false,
        server: {middlewareMode: true, hmr: false}, appType: "custom", logLevel: "silent",
    });
    const originalFetch = globalThis.fetch;
    try {
        const load = (name) => server.ssrLoadModule(`/src/${name}`);
        const {useSshSessionStore: sessions} = await load("features/execution/ssh-session.store.ts");
        const {useSshSessionOperations: operations} = await load("features/execution/ssh-session.operations.ts");
        const {useLocalApiSessionStore: local} = await load("app/api/local-api-session.store.ts");
        const {useHostSelectionStore: hosts} = await load("features/host/host.store.ts");
        const {getSshConnectionState: project} = await load("features/execution/ssh-connection-state.ts");
        const {SshSessionControls: Controls} = await load("features/execution/SshSessionControls.tsx");
        const {Header} = await load("app/Header.tsx");
        const {TerminalPanel} = await load("features/execution/TerminalPanel.tsx");
        const {HostSidebar} = await load("features/host/HostSidebar.tsx");
        const {AppShell} = await load("app/AppShell.tsx");
        const zh = (await load("app/i18n/locales/zh-CN.ts")).default;
        const en = (await load("app/i18n/locales/en-US.ts")).default;
        const hostA = {id: "host-a", name: "Sample Host A", address: "example.invalid:22", username: "operator"};
        const hostB = {...hostA, id: "host-b", name: "Sample Host B"};
        const connected = {
            session: {sessionId: "INTERNAL_SESSION_NOT_FOR_DISPLAY", status: "CONNECTED"},
            statusVerified: true
        };
        const unverified = {...connected, statusVerified: false};
        let networkCalls = 0;
        globalThis.fetch = async () => {
            networkCalls++;
            throw new Error("Rendering must not send requests");
        };

        await t.test("状态丢失确认能力时不再显示在线", () => {
            assert.equal(project(connected, undefined, false), "CONNECTED");
            assert.equal(project(unverified, undefined, false), "UNKNOWN");
            assert.equal(project(connected, undefined, true), "UNKNOWN");
            assert.equal(project(connected, {kind: "disconnect", pending: true}, true), "UNKNOWN");
            assert.equal(project(undefined, undefined, false), "DISCONNECTED");
            for (const status of ["CONNECTING", "CONNECTED", "DISCONNECTING", "DISCONNECTED", "FAILED"]) {
                assert.equal(project({
                    ...connected,
                    session: {...connected.session, status}
                }, undefined, false), status);
            }
        });

        for (const [language, messages] of [["zh-CN", zh], ["en-US", en]]) {
            const i18n = createInstance();
            await i18n.init({
                lng: language, resources: {[language]: {translation: messages}},
                interpolation: {escapeValue: false}
            });
            const render = (Component, props = {}) => renderToStaticMarkup(
                createElement(I18nextProvider, {i18n}, createElement(Component, props)),
            );
            const scenarios = [
                {name: "没有已知会话", state: "DISCONNECTED", enabled: [true, false, false]},
                {name: "已连接", tracked: connected, state: "CONNECTED", enabled: [false, true, true]},
                {
                    name: "正在连接",
                    operation: {kind: "connect", pending: true},
                    state: "CONNECTING",
                    enabled: [false, false, false]
                },
                {
                    name: "正在断开",
                    tracked: connected,
                    operation: {kind: "disconnect", pending: true},
                    state: "DISCONNECTING",
                    enabled: [false, false, false]
                },
                {
                    name: "查询期间禁止并发操作",
                    tracked: connected,
                    operation: {kind: "refresh", pending: true},
                    state: "CONNECTED",
                    enabled: [false, false, false]
                },
                {
                    name: "未知连接禁止重放",
                    operation: {kind: "connect", pending: false, failure: {outcomeUnknown: true}},
                    state: "UNKNOWN",
                    enabled: [false, false, false],
                    error: "unknownConnection"
                },
                {
                    name: "查询失败保留可核对入口", tracked: unverified,
                    operation: {kind: "refresh", pending: false, failure: {outcomeUnknown: false}},
                    state: "UNKNOWN", enabled: [false, true, true], error: "refreshFailed"
                },
                {
                    name: "断开结果未知仍可核对", tracked: unverified,
                    operation: {kind: "disconnect", pending: false, failure: {outcomeUnknown: true}},
                    state: "UNKNOWN", enabled: [false, true, true], error: "unknownDisconnection"
                },
                {
                    name: "待配置给出明确引导", operation: {
                        kind: "connect", pending: false,
                        failure: {code: "EXECUTION.CONFIGURATION_REQUIRED", outcomeUnknown: false}
                    },
                    state: "FAILED", enabled: [true, false, false], error: "configurationRequired"
                },
                ...[
                    ["认证失败", "EXECUTION.AUTHENTICATION_FAILED", "authenticationFailed"],
                    ["主机密钥不符", "EXECUTION.HOST_KEY_MISMATCH", "hostKeyMismatch"],
                    ["凭据不可用", "EXECUTION.CREDENTIAL_UNAVAILABLE", "credentialUnavailable"],
                ].map(([name, code, error]) => ({
                    name, operation: {kind: "connect", pending: false, failure: {code, outcomeUnknown: false}},
                    state: "FAILED", enabled: [true, false, false], error,
                })),
                {
                    name: "未知错误码安全兜底", operation: {
                        kind: "connect", pending: false,
                        failure: {code: "FUTURE.UNKNOWN", outcomeUnknown: false, message: "SYNTHETIC_DIAGNOSTIC_MARKER"}
                    },
                    state: "FAILED", enabled: [true, false, false], error: "failed"
                },
                {
                    name: "本地认证失效", tracked: connected, rejected: true,
                    state: "UNKNOWN", enabled: [false, false, false]
                },
                {
                    name: "配置加载期间禁用按钮", tracked: connected, disabled: true,
                    state: "CONNECTED", enabled: [false, false, false]
                },
            ];
            for (const scenario of scenarios) {
                await t.test(`${language}: ${scenario.name}`, () => {
                    sessions.setState({sessionsByHost: {"host-a": scenario.tracked, "host-b": connected}});
                    operations.setState({operationsByHost: {"host-a": scenario.operation}});
                    local.setState({rejected: scenario.rejected ?? false});
                    hosts.setState({
                        hosts: [hostA, hostB], selectedHostId: hostA.id,
                        loadState: {status: scenario.disabled ? "loading" : "ready"}
                    });

                    // React SSR 读取 Zustand 初始快照。仅在测试内同步快照，保持真实组件、
                    // Hook 和 Store；该检查不替代浏览器订阅、点击或原生 dialog 验收。
                    for (const store of [sessions, operations, local, hosts]) {
                        Object.assign(store.getInitialState(), store.getState());
                    }

                    const controls = render(Controls, {hostId: hostA.id, disabled: scenario.disabled});
                    const enabled = [...controls.matchAll(/<button\b([^>]*)>/g)]
                        .map((match) => !/\bdisabled=/.test(match[1]));
                    assert.deepEqual(enabled, scenario.enabled);
                    if (scenario.error) assert.ok(controls.includes(messages.sshSession.errors[scenario.error]));
                    if (scenario.rejected) assert.equal(controls.includes('role="alert"'), false);

                    const header = render(Header, {
                        connectionHost: hostA, sidebarVisible: true,
                        terminalVisible: true, assistantVisible: true, onToggleSidebar() {
                        }, onToggleTerminal() {
                        }, onToggleAssistant() {
                        }
                    });
                    const terminal = render(TerminalPanel);
                    const sidebar = render(HostSidebar);
                    const shell = render(AppShell);
                    for (const html of [controls, header, terminal, sidebar, shell]) {
                        assert.ok(html.includes(messages.sshSession.status[scenario.state]));
                        assert.equal(html.includes("INTERNAL_SESSION_NOT_FOR_DISPLAY"), false);
                        assert.equal(html.includes("SYNTHETIC_DIAGNOSTIC_MARKER"), false);
                        assert.equal(html.includes("sshSession."), false);
                    }
                    const statusText = messages.sshSession.status[scenario.state];
                    assert.ok(shell.split(statusText).length - 1 >= 4,
                        "AppShell 必须装配侧栏行、操作区、顶部栏和终端的共同状态");
                    assert.ok(terminal.includes(messages.sshSession.terminalPending));
                    const sidebarButtons = [...sidebar.matchAll(/<button\b([^>]*)>([\s\S]*?)<\/button>/g)];
                    const actionLabels = [messages.sshSession.connect, messages.sshSession.connecting,
                        messages.sshSession.refresh, messages.sshSession.refreshing,
                        messages.sshSession.disconnect, messages.sshSession.disconnecting];
                    const actionButtons = sidebarButtons.filter(match => actionLabels.includes(match[2].trim()));
                    assert.deepEqual(actionButtons.map(match => !/\bdisabled=/.test(match[1])), scenario.enabled);
                    assert.equal(networkCalls, 0);
                });
            }
        }
    } finally {
        globalThis.fetch = originalFetch;
        await server.close();
    }
});
