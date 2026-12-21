import assert from "node:assert/strict";
import test from "node:test";
import {createElement} from "react";
import {renderToStaticMarkup} from "react-dom/server";
import {createInstance} from "i18next";
import {I18nextProvider} from "react-i18next";
import {createServer} from "vite";

test("服务器身份确认弹窗的双语展示与操作边界", async (t) => {
    const server = await createServer({
        configFile: false, envFile: false,
        server: {middlewareMode: true, hmr: false},
        appType: "custom", logLevel: "silent",
    });
    try {
        const {HostKeyConfirmationDialog} = await server.ssrLoadModule("/src/features/host/HostKeyConfirmationDialog.tsx");
        const zh = (await server.ssrLoadModule("/src/app/i18n/locales/zh-CN.ts")).default;
        const en = (await server.ssrLoadModule("/src/app/i18n/locales/en-US.ts")).default;
        const challenge = {
            hostId: "INTERNAL_HOST_ID_NOT_FOR_DISPLAY",
            confirmationId: "INTERNAL_CONFIRMATION_ID_NOT_FOR_DISPLAY",
            hostname: "example.invalid", port: 2222, username: "operator",
            keyAlgorithm: "ssh-ed25519", fingerprint: "SHA256:" + "A".repeat(43),
            expiresAt: "2026-12-14T10:05:00Z",
        };
        for (const [language, messages] of [["zh-CN", zh], ["en-US", en]]) {
            const i18n = createInstance();
            await i18n.init({
                lng: language, resources: {[language]: {translation: messages}},
                interpolation: {escapeValue: false}
            });
            const render = (props) => renderToStaticMarkup(createElement(I18nextProvider, {i18n},
                createElement(HostKeyConfirmationDialog, {
                    challenge, pending: false,
                    onConfirm() {
                        throw new Error("Rendering must not grant trust");
                    },
                    onClose() {
                        throw new Error("Rendering must not close the dialog");
                    }, ...props
                })));
            for (const pending of [false, true]) {
                for (const disabled of [false, true]) {
                    await t.test(`${language}: pending=${pending}, disabled=${disabled}`, () => {
                        const html = render({pending, disabled});
                        assert.ok(html.includes(messages.hostKey.title));
                        for (const field of [challenge.hostname, String(challenge.port), challenge.username,
                            challenge.keyAlgorithm, challenge.fingerprint]) assert.ok(html.includes(field));
                        assert.ok(!html.includes(challenge.hostId));
                        assert.ok(!html.includes(challenge.confirmationId));
                        const buttons = [...html.matchAll(/<button\b([^>]*)>([\s\S]*?)<\/button>/g)];
                        const close = buttons.find(button => button[2] === messages.common.close);
                        const confirm = buttons.find(button => button[2] ===
                            (pending ? messages.hostKey.confirming : messages.hostKey.confirm));
                        assert.ok(close);
                        assert.ok(confirm);
                        assert.equal(/\bdisabled=/.test(close[1]), pending);
                        assert.equal(/\bdisabled=/.test(confirm[1]), pending || disabled);
                    });
                }
            }
            await t.test(`${language}: invalid expiry and escaped message`, () => {
                const html = render({
                    challenge: {...challenge, expiresAt: "not-a-date"},
                    errorMessage: "<script>synthetic</script>"
                });
                assert.ok(html.includes(messages.hostKey.invalidExpiry));
                assert.ok(html.includes('role="alert"'));
                assert.ok(!html.includes("<script>"));
                assert.ok(!html.includes("not-a-date"));
            });
        }
    } finally {
        await server.close();
    }
});
