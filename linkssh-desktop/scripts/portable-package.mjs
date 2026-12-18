import assert from "node:assert/strict";
import {createHash, randomUUID} from "node:crypto";
import {spawnSync} from "node:child_process";
import {
    copyFileSync,
    existsSync,
    lstatSync,
    mkdirSync,
    readdirSync,
    readFileSync,
    renameSync,
    statSync,
    writeFileSync
} from "node:fs";
import path from "node:path";
import {pathToFileURL} from "node:url";
import {desktopRoot, loadPackagePlan, verifyPackageInputs} from "./desktop-package.mjs";
import {checkOwnedPath} from "./prepare-bundled.mjs";

/** 复制白名单资源，不跟随链接或复制非普通文件。 */
export function copyPortableTree(source, destination) {
    const metadata = lstatSync(source);
    assert.ok(!metadata.isSymbolicLink(), "Portable inputs must not contain symbolic links");
    assert.ok(!/(?:\.db(?:-wal|-shm)?|\.sqlite3?|\.pem|\.pfx|\.p12|\.key|^\.env(?:\..*)?)$/i.test(path.basename(source)),
        "Portable inputs must not contain application databases or secret files");
    if (metadata.isDirectory()) {
        mkdirSync(destination, { recursive: true });
        for (const name of readdirSync(source).sort()) copyPortableTree(path.join(source, name), path.join(destination, name));
    } else {
        assert.ok(metadata.isFile(), "Portable inputs must be ordinary files");
        mkdirSync(path.dirname(destination), { recursive: true });
        copyFileSync(source, destination, 1);
    }
}

function filesIn(root, current = root) {
    return readdirSync(current).sort().flatMap(name => {
        const absolute = path.join(current, name);
        const metadata = lstatSync(absolute);
        assert.ok(!metadata.isSymbolicLink(), "Portable staging must not contain links");
        if (metadata.isDirectory()) return filesIn(root, absolute);
        assert.ok(metadata.isFile(), "Portable staging must contain only ordinary files");
        return [{ path: path.relative(root, absolute).split(path.sep).join("/"), size: metadata.size,
            sha256: createHash("sha256").update(readFileSync(absolute)).digest("hex") }];
    });
}

/** 整理一次构建的资源；绝不复制整个 target 目录。 */
export function stagePortable({ variant, executable, inputRoot, stageParent, version, profile, arch }) {
    assert.ok(["client", "bundled"].includes(variant), "Unknown portable distribution");
    assert.ok(["release", "debug"].includes(profile), "Unknown portable profile");
    assert.match(version, /^[A-Za-z0-9][A-Za-z0-9._+-]*$/, "Invalid portable version");
    assert.ok(!existsSync(stageParent), "Portable staging already exists");
    const rootName = variant === "bundled" ? "LinkSSH" : "LinkSSH-Client";
    const root = path.join(stageParent, rootName);
    mkdirSync(root, { recursive: true });
    copyPortableTree(executable, path.join(root, "linkssh-desktop.exe"));
    if (variant === "bundled") {
        checkOwnedPath(inputRoot, path.join(inputRoot, "backend/linkssh-backend.jar"));
        checkOwnedPath(inputRoot, path.join(inputRoot, "runtime"));
        copyPortableTree(path.join(inputRoot, "backend/linkssh-backend.jar"), path.join(root, "backend/linkssh-backend.jar"));
        copyPortableTree(path.join(inputRoot, "runtime"), path.join(root, "runtime"));
    } else {
        writeFileSync(path.join(root, "connection.example.json"), '{\n  "baseUrl": "https://ssh.example.com/linkssh"\n}\n', { flag: "wx" });
    }
    const description = variant === "bundled"
        ? "一体便携版包含内置后端与 Java Runtime，保持 backend/、runtime/ 与 EXE 同目录。应用只连接此本地后端。"
        : "纯客户端没有本地后端。首次启动前，将 connection.example.json 复制到 %APPDATA%\\com.lavyoung.ai.linkssh.client\\connection.json，并填写已独立部署的 LinkSSH 服务地址。不要在 URL 中填写密码或令牌。";
    writeFileSync(path.join(root, "README.txt"), `LinkSSH ${version} (${variant}, ${profile}, windows-${arch})\n\n` +
        `解压整个目录后运行 linkssh-desktop.exe，无需安装 LinkSSH。Windows 仍需要 WebView2 Runtime。\n${description}\n\n` +
        "数据和配置使用系统应用目录，不保存在 EXE 旁边；解压运行不等于数据随 U 盘迁移。\n" +
        "此产物未经代码签名。当前真实窗口/认证、远程身份认证及完整运行验收仍待完成；构建成功不代表可用于保存敏感凭据。\n" +
        (profile === "debug" ? "这是开发调试版，不是正式发布版。\n" : ""), { flag: "wx" });
    const files = filesIn(root);
    writeFileSync(path.join(root, "portable-manifest.json"), JSON.stringify({ schemaVersion: 1, variant, version,
        profile, platform: "win32", arch, files }, null, 2) + "\n", { flag: "wx" });
    return { rootName, root, files };
}

function run(binary, args, cwd = desktopRoot) {
    const result = spawnSync(binary, args, { cwd, stdio: "inherit", shell: false });
    if (result.error) throw result.error;
    assert.equal(result.status, 0, `Portable build command failed: ${path.basename(binary)}`);
}

/** Windows 原生 ZIP 交付，复用双制品构建守卫，不运行窗口或安装器。 */
export function buildPortable(variant, debug = false) {
    assert.equal(process.platform, "win32", "Portable ZIP currently supports native Windows builds only");
    const plan = loadPackagePlan(variant);
    verifyPackageInputs(plan);
    const profile = debug ? "debug" : "release";
    run(process.execPath, [path.join(desktopRoot, "scripts/desktop-package.mjs"), variant, "--no-bundle", "--ci", ...(debug ? ["--debug"] : [])]);
    const version = JSON.parse(readFileSync(path.join(plan.tauriRoot, "tauri.conf.json"), "utf8")).version;
    const outputDirectory = path.join(plan.targetDirectory, "portable");
    mkdirSync(outputDirectory, { recursive: true });
    const label = `LinkSSH-${variant}-${version}-windows-${process.arch}-${profile}-${randomUUID()}`;
    const stageParent = path.join(outputDirectory, `.stage-${label}`);
    const staged = stagePortable({ variant, executable: path.join(plan.targetDirectory, profile, "linkssh-desktop.exe"),
        inputRoot: path.join(plan.tauriRoot, "bundle-input"), stageParent, version, profile, arch: process.arch });
    const archive = path.join(outputDirectory, `${label}.zip`);
    const partialArchive = `${archive}.partial`;
    const powershell = path.join(process.env.SystemRoot ?? "C:\\Windows", "System32/WindowsPowerShell/v1.0/powershell.exe");
    run(powershell, ["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File",
        path.join(desktopRoot, "scripts/portable-archive.ps1"), "-SourceDirectory", stageParent,
        "-ArchivePath", partialArchive, "-RootName", staged.rootName]);
    assert.ok(!existsSync(archive), "Portable output already exists");
    renameSync(partialArchive, archive);
    const sha256 = createHash("sha256").update(readFileSync(archive)).digest("hex");
    writeFileSync(`${archive}.sha256`, `${sha256}  ${path.basename(archive)}\n`, { flag: "wx" });
    console.log(`Portable ZIP: ${archive}\nFiles: ${staged.files.length + 1}; bytes: ${statSync(archive).size}`);
    return archive;
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
    try {
        const [variant, ...extra] = process.argv.slice(2);
        assert.ok(extra.length === 0 || (extra.length === 1 && extra[0] === "--debug"), "Only --debug may be added");
        buildPortable(variant, extra.length === 1);
    } catch (error) { console.error(`Portable packaging failed: ${error.message}`); process.exitCode = 1; }
}
