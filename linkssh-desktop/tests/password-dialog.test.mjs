import assert from "node:assert/strict";
import test from "node:test";
import {createElement} from "react";
import {renderToStaticMarkup} from "react-dom/server";
import {createInstance} from "i18next";
import {I18nextProvider} from "react-i18next";
import {createServer} from "vite";

test("密码录入弹窗的双语及展示边界", async (t) => {
    const server = await createServer({
        configFile: false, envFile: false,
        server: {middlewareMode: true, hmr: false}, appType: "custom", logLevel: "silent"
    });
    try {
        const {HostPasswordDialog} = await server.ssrLoadModule("/src/features/host/HostPasswordDialog.tsx");
        const zh = (await server.ssrLoadModule("/src/app/i18n/locales/zh-CN.ts")).default;
        const en = (await server.ssrLoadModule("/src/app/i18n/locales/en-US.ts")).default;
        const target = {
            hostId: "INTERNAL_ID_NOT_FOR_DISPLAY",
            hostname: "example.invalid",
            port: 22,
            username: "operator"
        };
        for (const [language, messages] of [["zh-CN", zh], ["en-US", en]]) {
            const i18n = createInstance();
            await i18n.init({
                lng: language,
                resources: {[language]: {translation: messages}},
                interpolation: {escapeValue: false}
            });
            const render = props => renderToStaticMarkup(createElement(I18nextProvider, {i18n},
                createElement(HostPasswordDialog, {
                    target, pending: false,
                    onSubmit() {
                        throw new Error("Rendering must not save passwords");
                    }, onClose() {
                    }, ...props
                })));
            for (const pending of [false, true]) for (const disabled of [false, true]) {
                await t.test(`${language}: pending=${pending}, disabled=${disabled}`, () => {
                    const html = render({pending, disabled});
                    assert.ok(html.includes(messages.credential.title));
                    assert.ok(html.includes(messages.credential.notice));
                    assert.ok(!html.includes(target.hostId));
                    assert.ok(html.includes(target.hostname));
                    assert.ok(html.includes('type="password"'));
                    assert.ok(html.includes('value=""'));
                    assert.ok(!html.includes('required=""'), "保留既有空密码协议语义");
                    const buttons = [...html.matchAll(/<button\b([^>]*)>([\s\S]*?)<\/button>/g)];
                    const close = buttons.find(button => button[2] === messages.common.close);
                    const save = buttons.find(button => button[2] === (pending ? messages.credential.saving : messages.credential.save));
                    assert.ok(close);
                    assert.ok(save);
                    assert.equal(/\bdisabled=/.test(close[1]), pending);
                    assert.equal(/\bdisabled=/.test(save[1]), pending || disabled);
                });
            }
            await t.test(`${language}: safe error text`, () => {
                const html = render({errorMessage: "<script>synthetic</script>"});
                assert.ok(html.includes('role="alert"'));
                assert.ok(!html.includes("<script>"));
            });
        }
    } finally {
        await server.close();
    }
});
