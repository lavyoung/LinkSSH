import assert from "node:assert/strict";
import {spawnSync} from "node:child_process";
import {
    existsSync,
    mkdirSync,
    mkdtempSync,
    readdirSync,
    readFileSync,
    realpathSync,
    rmSync,
    symlinkSync,
    writeFileSync
} from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import {desktopRoot} from "../scripts/desktop-package.mjs";
import {copyPortableTree, stagePortable} from "../scripts/portable-package.mjs";

function fixture(t) {
    const parent = realpathSync(os.tmpdir());
    const directory = mkdtempSync(path.join(parent, "linkssh-portable-test-"));
    t.after(() => {
        const resolved = realpathSync(directory);
        assert.equal(path.dirname(resolved), parent);
        assert.ok(path.basename(resolved).startsWith("linkssh-portable-test-"));
        rmSync(resolved, { recursive: true });
    });
    const executable = path.join(directory, "source.exe");
    writeFileSync(executable, "synthetic executable");
    const inputRoot = path.join(directory, "inputs");
    mkdirSync(path.join(inputRoot, "backend"), { recursive: true });
    mkdirSync(path.join(inputRoot, "runtime/bin"), { recursive: true });
    writeFileSync(path.join(inputRoot, "backend/linkssh-backend.jar"), "synthetic jar");
    writeFileSync(path.join(inputRoot, "runtime/bin/java.exe"), "synthetic runtime");
    writeFileSync(path.join(inputRoot, "prepared-inputs.json"), "do not ship");
    return { directory, variant: "client", executable, inputRoot, stageParent: path.join(directory, "stage"),
        version: "0.1.0", profile: "debug", arch: "x64" };
}

test("纯客户端仅整理 EXE、说明和配置示例，不携带现有后端输入", t => {
    const options = fixture(t);
    const staged = stagePortable(options);
    assert.deepEqual(readdirSync(staged.root).sort(), ["README.txt", "connection.example.json", "linkssh-desktop.exe", "portable-manifest.json"]);
    assert.equal(existsSync(path.join(staged.root, "backend")), false);
    assert.equal(existsSync(path.join(staged.root, "runtime")), false);
    assert.ok(readFileSync(path.join(staged.root, "README.txt"), "utf8").includes("开发调试版"));
});

test("一体版只携带声明的 JAR 和完整 Runtime，不混入准备清单", t => {
    const options = { ...fixture(t), variant: "bundled" };
    const staged = stagePortable(options);
    assert.ok(existsSync(path.join(staged.root, "backend/linkssh-backend.jar")));
    assert.ok(existsSync(path.join(staged.root, "runtime/bin/java.exe")));
    assert.equal(existsSync(path.join(staged.root, "prepared-inputs.json")), false);
    assert.equal(existsSync(path.join(staged.root, "connection.example.json")), false);
    assert.ok(staged.files.every(file => /^[a-f0-9]{64}$/.test(file.sha256)));
});

test("旧整理目录拒绝覆盖", t => {
    const options = fixture(t);
    stagePortable(options);
    assert.throws(() => stagePortable(options), /staging already exists/);
});

test("非法版本和交付类型拒绝", t => {
    const options = fixture(t);
    assert.throws(() => stagePortable({ ...options, version: "../escape" }), /Invalid portable version/);
    assert.throws(() => stagePortable({ ...options, variant: "unknown" }), /Unknown portable distribution/);
});

test("Runtime 中的数据库污染拒绝打包", t => {
    const options = { ...fixture(t), variant: "bundled" };
    writeFileSync(path.join(options.inputRoot, "runtime/user.db"), "synthetic database");
    assert.throws(() => stagePortable(options), /databases or secret files/);
});

test("便携资源复制拒绝目录链接", t => {
    const options = fixture(t);
    const link = path.join(options.directory, "linked");
    try { symlinkSync(options.inputRoot, link, process.platform === "win32" ? "junction" : "dir"); }
    catch (error) {
        if (["EPERM", "EACCES"].includes(error.code)) { t.skip("Cannot create directory links"); return; }
        throw error;
    }
    assert.throws(() => copyPortableTree(link, path.join(options.directory, "copy")), /symbolic links/);
});

for (const variant of ["client", "bundled"]) {
    test(`${variant} 真实 ZIP 创建、内容篡改及文件混入拒绝`, { skip: process.platform !== "win32" }, t => {
        const options = { ...fixture(t), variant };
        if (variant === "bundled") writeFileSync(path.join(options.inputRoot, "runtime/bin/说明.txt"), "synthetic Unicode filename");
        const staged = stagePortable(options);
        const powershell = path.join(process.env.SystemRoot, "System32/WindowsPowerShell/v1.0/powershell.exe");
        const invoke = filename => spawnSync(powershell, ["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File",
            path.join(desktopRoot, "scripts/portable-archive.ps1"), "-SourceDirectory", options.stageParent,
            "-ArchivePath", path.join(options.directory, filename), "-RootName", staged.rootName], { encoding: "utf8", shell: false });
        const success = invoke("valid.zip");
        assert.equal(success.status, 0, success.stderr);
        assert.ok(existsSync(path.join(options.directory, "valid.zip")));
        const executable = path.join(staged.root, "linkssh-desktop.exe");
        const original = readFileSync(executable);
        const modified = Buffer.from(original);
        modified[0] ^= 1;
        writeFileSync(executable, modified);
        assert.notEqual(invoke("tampered.zip").status, 0);
        writeFileSync(executable, original);
        writeFileSync(path.join(staged.root, "undeclared.txt"), "synthetic unexpected file");
        assert.notEqual(invoke("contaminated.zip").status, 0);
    });
}
