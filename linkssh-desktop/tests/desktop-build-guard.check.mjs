import assert from "node:assert/strict";
import {spawnSync} from "node:child_process";
import {readFileSync} from "node:fs";
import path from "node:path";
import test from "node:test";
import {desktopRoot} from "../scripts/desktop-package.mjs";

const client = JSON.parse(readFileSync(path.join(desktopRoot, "src-tauri/tauri.client.conf.json"), "utf8"));

function assertBuildRefused(config, features, expected) {
    const environment = {
        ...process.env,
        LINKSSH_PACKAGE_VARIANT: "client",
        TAURI_CONFIG: JSON.stringify(config),
        CARGO_TARGET_DIR: path.join(desktopRoot, "src-tauri/target"),
    };
    delete environment.CARGO_FEATURE_BUNDLED_BACKEND;
    const result = spawnSync("cargo", ["check", "--manifest-path", "src-tauri/Cargo.toml", "--locked", ...features], {
        cwd: desktopRoot,
        env: environment,
        encoding: "utf8",
        timeout: 300_000,
        shell: false,
    });
    assert.ifError(result.error);
    assert.notEqual(result.status, 0, "Conflicting distribution must not compile");
    assert.ok(result.stderr.includes(expected), "Expected distribution guard did not reject the build");
}

test("编译守卫拒绝纯客户端启用本地后端 feature", () => {
    assertBuildRefused(client, ["--features", "bundled-backend"], "Distribution and Cargo features disagree");
});

test("编译守卫拒绝纯客户端夹带后端资源", () => {
    const config = structuredClone(client);
    config.bundle.resources = { "bundle-input/backend/linkssh-backend.jar": "backend/linkssh-backend.jar" };
    assertBuildRefused(config, [], "Client distribution must not contain backend resources");
});
