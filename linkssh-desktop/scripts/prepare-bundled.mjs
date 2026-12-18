import assert from "node:assert/strict";
import {createHash, randomUUID} from "node:crypto";
import {spawnSync} from "node:child_process";
import {
    closeSync,
    copyFileSync,
    existsSync,
    lstatSync,
    mkdirSync,
    openSync,
    readFileSync,
    realpathSync,
    renameSync,
    unlinkSync,
    writeFileSync
} from "node:fs";
import path from "node:path";
import {pathToFileURL} from "node:url";
import {desktopRoot, loadPackagePlan, verifyPackageInputs} from "./desktop-package.mjs";

export const runtimeModules = ["java.se", "jdk.crypto.ec", "jdk.unsupported", "jdk.charsets", "jdk.zipfs"];
const runtimeFiles = ["release", "lib/modules", process.platform === "win32" ? "bin/java.exe" : "bin/java"];
const repositoryRoot = path.dirname(desktopRoot);

export function digest(filename) {
    return createHash("sha256").update(readFileSync(filename)).digest("hex");
}

/** 所有准备、备份和回滚目标必须位于专用目录内，拒绝路径跳转和链接父目录。 */
export function checkOwnedPath(root, filename) {
    root = path.resolve(root);
    filename = path.resolve(filename);
    const relative = path.relative(root, filename);
    assert.ok(relative && !relative.startsWith(`..${path.sep}`) && relative !== ".." && !path.isAbsolute(relative),
        "Preparation target must stay inside bundle-input");
    for (let current = filename; ; current = path.dirname(current)) {
        if (existsSync(current)) assert.ok(!lstatSync(current).isSymbolicLink(), "Preparation paths must not use symbolic links");
        if (current === root) break;
    }
    return filename;
}

/** 未经清单管理的既有资源拒绝覆盖；管理资源若被改动也保留原样。 */
export function inspectExisting(root) {
    const manifestPath = checkOwnedPath(root, path.join(root, "prepared-inputs.json"));
    const backend = checkOwnedPath(root, path.join(root, "backend/linkssh-backend.jar"));
    const runtime = checkOwnedPath(root, path.join(root, "runtime"));
    if (!existsSync(manifestPath)) {
        assert.ok(!existsSync(backend) && !existsSync(runtime), "Existing bundle inputs have no preparation manifest; refusing overwrite");
        return null;
    }
    const previous = JSON.parse(readFileSync(manifestPath, "utf8"));
    assert.equal(previous.schemaVersion, 1, "Unknown preparation manifest version");
    assert.equal(digest(backend), previous.backendSha256, "Prepared backend was changed outside this script");
    for (const relative of runtimeFiles) {
        const filename = checkOwnedPath(root, path.join(runtime, relative));
        assert.equal(digest(filename), previous.runtimeHashes?.[relative], "Prepared runtime was changed outside this script");
    }
    return previous;
}

/** 先备份已管理资源；任一安装失败时逆序恢复，不删除旧资源。 */
export function promoteInputs(root, items, move = renameSync) {
    const backup = checkOwnedPath(root, path.join(root, ".history", randomUUID()));
    mkdirSync(backup, {recursive: true});
    const operations = [];
    try {
        for (const [index, item] of items.entries()) {
            const source = checkOwnedPath(root, item.source);
            const target = checkOwnedPath(root, item.target);
            const saved = checkOwnedPath(root, path.join(backup, String(index)));
            mkdirSync(path.dirname(target), {recursive: true});
            const operation = {source, target, saved, backedUp: false, installed: false};
            operations.push(operation);
            if (existsSync(target)) {
                move(target, saved);
                operation.backedUp = true;
            }
            move(source, target);
            operation.installed = true;
        }
    } catch (failure) {
        const failures = [failure];
        for (const operation of operations.reverse()) {
            try {
                checkOwnedPath(root, operation.target);
                if (operation.installed) move(operation.target, operation.source);
                if (operation.backedUp) move(operation.saved, operation.target);
            } catch (rollbackFailure) {
                failures.push(rollbackFailure);
            }
        }
        if (failures.length > 1) throw new AggregateError(failures, "Preparation failed and rollback needs inspection");
        throw failure;
    }
    return backup;
}

function run(binary, args, env, {capture = false, cwd = repositoryRoot} = {}) {
    const result = spawnSync(binary, args, {
        cwd,
        env,
        shell: false,
        encoding: "utf8",
        stdio: capture ? "pipe" : "inherit"
    });
    if (result.error) throw result.error;
    if (result.status !== 0) throw new Error(`Preparation command failed: ${path.basename(binary)} (exit ${result.status})`);
    return `${result.stdout ?? ""}\n${result.stderr ?? ""}`;
}

function verifyRuntime(runtime, env) {
    const java = path.join(runtime, process.platform === "win32" ? "bin/java.exe" : "bin/java");
    assert.match(readFileSync(path.join(runtime, "release"), "utf8"), /^JAVA_VERSION="21(?:[.+-]|[\"])/m, "Runtime must be Java 21");
    const modules = run(java, ["--list-modules"], env, {capture: true});
    for (const name of runtimeModules) assert.ok(modules.split(/\r?\n/).some(line => line.startsWith(`${name}@`)), `Runtime module missing: ${name}`);
    run(java, ["-version"], env);
}

/** 构建与准备二进制输入，不启动后端、桌面窗口或安装器。 */
export function prepareBundled(jdkHome) {
    assert.ok(jdkHome, "Specify --jdk-home or JAVA_HOME for JDK 21");
    const jdk = realpathSync(jdkHome);
    const tool = name => path.join(jdk, "bin", process.platform === "win32" ? `${name}.exe` : name);
    const release = readFileSync(path.join(jdk, "release"), "utf8");
    assert.match(release, /^JAVA_VERSION="21(?:[.+-]|[\"])/m, "Preparation requires JDK 21");
    for (const name of ["java", "jar", "jlink"]) assert.ok(existsSync(tool(name)), `JDK tool missing: ${name}`);
    assert.ok(existsSync(path.join(jdk, "jmods")), "JDK jmods directory is missing");
    const env = {
        ...process.env,
        JAVA_HOME: jdk,
        PATH: `${path.join(jdk, "bin")}${path.delimiter}${process.env.PATH ?? ""}`
    };
    const tauriRoot = realpathSync(path.join(desktopRoot, "src-tauri"));
    const root = checkOwnedPath(tauriRoot, path.join(tauriRoot, "bundle-input"));
    mkdirSync(root, {recursive: true});
    const lockPath = checkOwnedPath(root, path.join(root, ".prepare.lock"));
    const lock = openSync(lockPath, "wx");
    closeSync(lock);
    try {
        const previous = inspectExisting(root);
        const stage = checkOwnedPath(root, path.join(root, `.prepare-${randomUUID()}`));
        mkdirSync(stage);
        console.log("[1/5] Building backend with project Maven configuration and JDK 21");
        if (process.platform === "win32") {
            // 固定命令，无动态路径插值；文件操作始终由本脚本的 Node fs 执行。
            run(process.env.ComSpec ?? "cmd.exe", ["/d", "/s", "/c", "mvn.cmd -B -pl linkssh-bootstrap -am package"], env);
        } else run("mvn", ["-B", "-pl", "linkssh-bootstrap", "-am", "package"], env);

        const pom = readFileSync(path.join(repositoryRoot, "pom.xml"), "utf8");
        const revision = /<revision>\s*([^<]+?)\s*<\/revision>/.exec(pom)?.[1];
        assert.match(revision ?? "", /^[A-Za-z0-9][A-Za-z0-9._+-]*$/, "Cannot resolve project revision");
        const sourceJar = path.join(repositoryRoot, "linkssh-bootstrap/target", `linkssh-bootstrap-${revision}.jar`);
        const entries = run(tool("jar"), ["tf", sourceJar], env, {capture: true});
        for (const entry of ["org/springframework/boot/loader/launch/JarLauncher.class",
            "BOOT-INF/classes/com/lavyoung/ai/linkssh/session/LinkSshLocalApiReadySignal.class"]) {
            assert.ok(entries.split(/\r?\n/).includes(entry), `Backend JAR is missing ${entry}`);
        }
        assert.match(entries, /BOOT-INF\/lib\/jna-[0-9]/, "Backend JAR must include JNA");
        assert.match(entries, /BOOT-INF\/lib\/sqlite-jdbc-/, "Backend JAR must include SQLite JDBC");
        console.log("[2/5] Executable backend JAR verified");
        const stagedJar = path.join(stage, "backend.jar");
        copyFileSync(sourceJar, stagedJar);

        const fingerprint = createHash("sha256").update(JSON.stringify({
            release,
            modules: runtimeModules,
            compression: "zip-6",
            platform: process.platform,
            arch: process.arch
        })).digest("hex");
        const reuse = previous?.runtimeFingerprint === fingerprint;
        const runtime = reuse ? path.join(root, "runtime") : path.join(stage, "runtime");
        console.log(`[3/5] ${reuse ? "Reusing verified" : "Generating"} Java 21 runtime`);
        if (!reuse) run(tool("jlink"), ["--module-path", path.join(jdk, "jmods"), "--add-modules", runtimeModules.join(","),
            "--strip-debug", "--no-header-files", "--no-man-pages", "--compress=zip-6", "--output", runtime], env);
        verifyRuntime(runtime, env);
        const manifest = {
            schemaVersion: 1, revision, backendSha256: digest(stagedJar), runtimeFingerprint: fingerprint,
            runtimeHashes: Object.fromEntries(runtimeFiles.map(name => [name, digest(path.join(runtime, name))])),
            modules: runtimeModules,
        };
        const stagedManifest = path.join(stage, "prepared-inputs.json");
        writeFileSync(stagedManifest, `${JSON.stringify(manifest, null, 2)}\n`, {flag: "wx"});
        console.log("[4/5] Promoting prepared inputs with backups");
        const items = [{source: stagedJar, target: path.join(root, "backend/linkssh-backend.jar")}];
        if (!reuse) items.push({source: runtime, target: path.join(root, "runtime")});
        items.push({source: stagedManifest, target: path.join(root, "prepared-inputs.json")});
        promoteInputs(root, items);
        verifyPackageInputs(loadPackagePlan("bundled"));
        console.log("[5/5] Bundled inputs ready; backend and desktop were not launched");
        return manifest;
    } finally {
        unlinkSync(checkOwnedPath(root, lockPath));
    }
}

function main() {
    const args = process.argv.slice(2);
    assert.ok(args.length === 0 || (args.length === 2 && args[0] === "--jdk-home"), "Usage: prepare-bundled.mjs [--jdk-home <JDK 21 path>]");
    prepareBundled(args[1] ?? process.env.JAVA_HOME);
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
    try {
        main();
    } catch (error) {
        console.error(`Bundled preparation failed: ${error.message}`);
        process.exitCode = 1;
    }
}
