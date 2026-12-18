import assert from "node:assert/strict";
import test from "node:test";
import {createElement} from "react";
import {renderToStaticMarkup} from "react-dom/server";
import {createInstance} from "i18next";
import {I18nextProvider} from "react-i18next";
import {createServer} from "vite";

test("会话失效表单支持双语，保存禁用与取消权限独立", async t => {
    const server = await createServer({
        configFile: false, envFile: false,
        server: {middlewareMode: true, hmr: false},
        appType: "custom", logLevel: "silent",
    });
    try {
        const {HostConfigurationForm} = await server.ssrLoadModule("/src/features/host/HostConfigurationForm.tsx");
        const zh = (await server.ssrLoadModule("/src/app/i18n/locales/zh-CN.ts")).default;
        const en = (await server.ssrLoadModule("/src/app/i18n/locales/en-US.ts")).default;
        for (const [language, messages] of [["zh-CN", zh], ["en-US", en]]) {
            const i18n = createInstance();
            await i18n.init({lng: language, resources: {[language]: {translation: messages}},
                interpolation: {escapeValue: false}});
            for (const [pending, disabled] of [[false, false], [false, true], [true, false], [true, true]]) {
                await t.test(`${language}: pending=${pending}, rejected=${disabled}`, () => {
                    const html = renderToStaticMarkup(createElement(I18nextProvider, {i18n},
                        createElement(HostConfigurationForm, {
                            pending, disabled,
                            initialValue: {displayName: "synthetic draft", hostname: "192.0.2.10", port: 22, username: "tester"},
                            errorMessage: disabled ? messages.localApiSession.description : undefined,
                            onSubmit: () => { throw new Error("Rendering must never submit"); },
                            onCancel: () => {},
                        })));
                    const buttons = [...html.matchAll(/<button\b([^>]*)>([\s\S]*?)<\/button>/g)];
                    const cancel = buttons.find(button => button[2] === messages.hostForm.cancel);
                    const save = buttons.find(button => button[2] === (pending ? messages.hostForm.saving : messages.hostForm.save));
                    assert.ok(cancel);
                    assert.ok(save);
                    assert.equal(/\bdisabled=/.test(cancel[1]), pending, "Session rejection alone must not trap the user in a dialog");
                    assert.equal(/\bdisabled=/.test(save[1]), pending || disabled);
                    const fieldset = /<fieldset\b([^>]*)>/.exec(html);
                    assert.ok(fieldset);
                    assert.equal(/\bdisabled=/.test(fieldset[1]), pending || disabled);
                    assert.ok(html.includes('value="synthetic draft"'), "Disabling must retain the draft");
                    assert.equal(html.includes(messages.localApiSession.description), disabled);
                });
            }
        }
    } finally {
        await server.close();
    }
});
