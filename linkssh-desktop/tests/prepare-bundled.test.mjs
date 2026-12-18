import assert from "node:assert/strict";
import {
    existsSync,
    mkdirSync,
    mkdtempSync,
    readFileSync,
    realpathSync,
    renameSync,
    rmSync,
    symlinkSync,
    writeFileSync
} from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import {checkOwnedPath, digest, inspectExisting, prepareBundled, promoteInputs} from "../scripts/prepare-bundled.mjs";

function fixture(t) {
    const parent = realpathSync(os.tmpdir());
    const root = mkdtempSync(path.join(parent, "linkssh-prepare-script-test-"));
    t.after(() => {
        const resolved = realpathSync(root);
        assert.equal(path.dirname(resolved), parent);
        assert.ok(path.basename(resolved).startsWith("linkssh-prepare-script-test-"));
        rmSync(resolved, { recursive: true });
    });
    return root;
}

function write(root, name, value) {
    const filename = path.join(root, name);
    mkdirSync(path.dirname(filename), { recursive: true });
    writeFileSync(filename, value);
    return filename;
}

test("空资源目录可首次准备", t => {
    assert.equal(inspectExisting(fixture(t)), null);
});

test("无清单旧资源拒绝覆盖并保留原文件", t => {
    const root = fixture(t);
    const backend = write(root, "backend/linkssh-backend.jar", "existing archive");
    assert.throws(() => inspectExisting(root), /no preparation manifest/);
    assert.equal(readFileSync(backend, "utf8"), "existing archive");
});

test("清单校验已有资源，外部修改后拒绝继续", t => {
    const root = fixture(t);
    const backend = write(root, "backend/linkssh-backend.jar", "managed archive");
    const runtimeHashes = {};
    for (const name of ["release", "lib/modules", process.platform === "win32" ? "bin/java.exe" : "bin/java"]) {
        const filename = write(root, `runtime/${name}`, `synthetic ${name}`);
        runtimeHashes[name] = digest(filename);
    }
    write(root, "prepared-inputs.json", JSON.stringify({ schemaVersion: 1, backendSha256: digest(backend), runtimeHashes }));
    assert.equal(inspectExisting(root).schemaVersion, 1);
    writeFileSync(backend, "external change");
    assert.throws(() => inspectExisting(root), /backend was changed/);
});

test("未知清单版本拒绝使用", t => {
    const root = fixture(t);
    write(root, "prepared-inputs.json", JSON.stringify({ schemaVersion: 42 }));
    assert.throws(() => inspectExisting(root), /Unknown preparation manifest version/);
});

test("准备目标不能越过专用根目录", t => {
    const root = fixture(t);
    assert.throws(() => checkOwnedPath(root, path.join(root, "../outside")), /inside bundle-input/);
    assert.throws(() => checkOwnedPath(root, root), /inside bundle-input/);
});

test("链接父目录不能把写入重定向到其他目录", t => {
    const root = fixture(t);
    const outside = fixture(t);
    const link = path.join(root, "linked");
    try { symlinkSync(outside, link, process.platform === "win32" ? "junction" : "dir"); }
    catch (error) {
        if (["EPERM", "EACCES"].includes(error.code)) { t.skip("Environment cannot create a test directory link"); return; }
        throw error;
    }
    assert.throws(() => checkOwnedPath(root, path.join(link, "backend.jar")), /symbolic links/);
    assert.equal(existsSync(path.join(outside, "backend.jar")), false);
});

test("受管理资源更新保留旧备份", t => {
    const root = fixture(t);
    const target = write(root, "backend/linkssh-backend.jar", "old");
    const source = write(root, ".prepare-test/backend.jar", "new");
    const backup = promoteInputs(root, [{ source, target }]);
    assert.equal(readFileSync(target, "utf8"), "new");
    assert.equal(readFileSync(path.join(backup, "0"), "utf8"), "old");
});

test("后续资源安装失败时回滚所有已替换资源", t => {
    const root = fixture(t);
    const target = write(root, "backend/linkssh-backend.jar", "old archive");
    const manifest = write(root, "prepared-inputs.json", "old manifest");
    const source = write(root, ".prepare-test/backend.jar", "new archive");
    const next = write(root, ".prepare-test/next-manifest", "new manifest");
    let failed = false;
    assert.throws(() => promoteInputs(root, [{ source, target }, { source: next, target: manifest }], (from, to) => {
        if (from === next && !failed) { failed = true; throw new Error("synthetic promotion failure"); }
        renameSync(from, to);
    }), /synthetic promotion failure/);
    assert.equal(readFileSync(target, "utf8"), "old archive");
    assert.equal(readFileSync(manifest, "utf8"), "old manifest");
    assert.equal(readFileSync(source, "utf8"), "new archive");
});

test("JDK 不是 21 时在构建及资源修改前拒绝", t => {
    const jdk = fixture(t);
    write(jdk, "release", 'JAVA_VERSION="17.0.12"\n');
    assert.throws(() => prepareBundled(jdk), /Preparation requires JDK 21/);
});
