import assert from "node:assert/strict";
import {cpSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync} from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import {desktopRoot, loadPackagePlan, packageArguments, verifyPackageInputs} from "../scripts/desktop-package.mjs";

function fixture(t) {
    const parent = realpathSync(os.tmpdir());
    const root = mkdtempSync(path.join(parent, "linkssh-packaging-test-"));
    mkdirSync(path.join(root, "src-tauri"));
    for (const name of ["tauri.conf.json", "tauri.bundled.conf.json", "tauri.client.conf.json"]) {
        cpSync(path.join(desktopRoot, "src-tauri", name), path.join(root, "src-tauri", name));
    }
    t.after(() => {
        const resolved = realpathSync(root);
        assert.equal(path.dirname(resolved), parent);
        assert.ok(path.basename(resolved).startsWith("linkssh-packaging-test-"));
        rmSync(resolved, { recursive: true });
    });
    return root;
}

function mutate(root, name, change) {
    const filename = path.join(root, "src-tauri", name);
    const config = JSON.parse(readFileSync(filename, "utf8"));
    change(config);
    writeFileSync(filename, JSON.stringify(config));
}

function runtimeInputs(root, version = "21.0.4", signature = [0x50, 0x4b, 0x03, 0x04]) {
    const base = path.join(root, "src-tauri/bundle-input");
    mkdirSync(path.join(base, "backend"), { recursive: true });
    mkdirSync(path.join(base, "runtime/bin"), { recursive: true });
    mkdirSync(path.join(base, "runtime/lib"), { recursive: true });
    writeFileSync(path.join(base, "backend/linkssh-backend.jar"), Buffer.from(signature));
    writeFileSync(path.join(base, "runtime/bin/java.exe"), "synthetic runtime placeholder");
    writeFileSync(path.join(base, "runtime/release"), `JAVA_VERSION="${version}"\n`);
    writeFileSync(path.join(base, "runtime/lib/modules"), "synthetic runtime placeholder");
}

test("两种实际配置具有独立标识、资源和输出目录", () => {
    const bundled = loadPackagePlan("bundled");
    const client = loadPackagePlan("client");
    assert.notEqual(bundled.targetDirectory, client.targetDirectory);
    assert.notEqual(bundled.selected.identifier, client.selected.identifier);
    assert.deepEqual(client.selected.build.features, []);
    assert.deepEqual(client.selected.bundle.resources, []);
    assert.deepEqual(bundled.selected.build.features, ["bundled-backend"]);
    assert.equal(Object.keys(bundled.selected.bundle.resources).length, 2);
});

test("未知交付类型必须拒绝", () => {
    for (const variant of [undefined, "", "remote", "local", "../bundled"]) {
        assert.throws(() => loadPackagePlan(variant), /Choose bundled or client/);
    }
});

test("共享配置不得隐式携带后端资源", t => {
    const root = fixture(t);
    mutate(root, "tauri.conf.json", config => { config.bundle.resources = ["bundle-input/"]; });
    assert.throws(() => loadPackagePlan("client", root), /Shared config must not embed backend resources/);
});

test("纯客户端禁止混入本地编译 feature", t => {
    const root = fixture(t);
    mutate(root, "tauri.client.conf.json", config => { config.build.features = ["bundled-backend"]; });
    assert.throws(() => loadPackagePlan("client", root), /Selected features disagree/);
});

test("纯客户端禁止混入后端资源和外部程序", t => {
    const root = fixture(t);
    mutate(root, "tauri.client.conf.json", config => { config.bundle.resources = ["bundle-input/backend/linkssh-backend.jar"]; });
    assert.throws(() => loadPackagePlan("client", root), /Selected resource list disagrees/);
    mutate(root, "tauri.client.conf.json", config => {
        config.bundle.resources = [];
        config.bundle.externalBin = ["java"];
    });
    assert.throws(() => loadPackagePlan("client", root), /External binaries require/);
});

test("即使本地已有一体包资源，纯客户端清单也保持为空", t => {
    const root = fixture(t);
    runtimeInputs(root);
    const plan = loadPackagePlan("client", root);
    verifyPackageInputs(plan, "win32");
    assert.deepEqual(plan.selected.bundle.resources, []);
});

test("一体包缺少资源时拒绝打包", t => {
    const root = fixture(t);
    assert.throws(() => verifyPackageInputs(loadPackagePlan("bundled", root), "win32"), /Missing bundled package input/);
});

test("一体包要求 Java 21 并检查 JAR 文件头", t => {
    const root = fixture(t);
    const plan = loadPackagePlan("bundled", root);
    runtimeInputs(root);
    verifyPackageInputs(plan, "win32");
    runtimeInputs(root, "17.0.12");
    assert.throws(() => verifyPackageInputs(plan, "win32"), /Bundled runtime must be Java 21/);
    runtimeInputs(root, "21.0.4", [0x00, 0x00, 0x00, 0x00]);
    assert.throws(() => verifyPackageInputs(plan, "win32"), /Backend input must be a JAR/);
});

test("一体包不允许删除后端映射或添加通配资源", t => {
    const root = fixture(t);
    mutate(root, "tauri.bundled.conf.json", config => { config.bundle.resources["**/*"] = ""; });
    assert.throws(() => loadPackagePlan("bundled", root), /Selected resource list disagrees/);
});

test("附加参数不能改变制品、配置、feature 或平台", () => {
    const plan = loadPackagePlan("client");
    assert.deepEqual(packageArguments(plan, ["--debug", "--no-bundle"]), [...plan.args, "--debug", "--no-bundle"]);
    for (const argument of ["--config", "--features", "--target", "--runner", "--", "bundled-backend"]) {
        assert.throws(() => packageArguments(plan, [argument]), /Only --debug/);
    }
});
