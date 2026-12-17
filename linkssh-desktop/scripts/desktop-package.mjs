import assert from "node:assert/strict";
import {spawnSync} from "node:child_process";
import {closeSync, openSync, readFileSync, readSync, statSync} from "node:fs";
import path from "node:path";
import {fileURLToPath, pathToFileURL} from "node:url";

export const desktopRoot = fileURLToPath(new URL("../", import.meta.url));

const backendResources = {
    "bundle-input/backend/linkssh-backend.jar": "backend/linkssh-backend.jar",
    "bundle-input/runtime/": "runtime/",
};

/** 创建受控构建计划，不启动打包工具或本地后端。 */
export function loadPackagePlan(variant, root = desktopRoot) {
    assert.ok(["bundled", "client"].includes(variant), "Choose bundled or client distribution");
    const tauriRoot = path.join(root, "src-tauri");
    const base = JSON.parse(readFileSync(path.join(tauriRoot, "tauri.conf.json"), "utf8"));
    const configPath = path.join(tauriRoot, `tauri.${variant}.conf.json`);
    const selected = JSON.parse(readFileSync(configPath, "utf8"));

    assert.deepEqual(base.build.features, [], "Shared config must not enable backend features");
    assert.deepEqual(base.bundle.resources, [], "Shared config must not embed backend resources");
    assert.deepEqual(base.bundle.externalBin, [], "Shared config must not embed external binaries");
    assert.deepEqual(selected.build.features, variant === "bundled" ? ["bundled-backend"] : [],
        "Selected features disagree with distribution");
    assert.deepEqual(selected.bundle.resources, variant === "bundled" ? backendResources : [],
        "Selected resource list disagrees with distribution");
    assert.deepEqual(selected.bundle.externalBin, [], "External binaries require a separate packaging decision");
    assert.equal(selected.identifier, variant === "bundled" ? "com.lavyoung.ai.linkssh" : "com.lavyoung.ai.linkssh.client",
        "Installer identity disagrees with distribution");

    return {
        variant,
        root,
        tauriRoot,
        configPath,
        selected,
        targetDirectory: path.join(tauriRoot, "target", variant),
        args: ["build", "--config", configPath],
    };
}

/** 一体包必须先有实际后端制品和 Java 21 Runtime；纯客户端无需这些资源。 */
export function verifyPackageInputs(plan, platform = process.platform) {
    if (plan.variant === "client") {
        return;
    }

    const runtime = "bundle-input/runtime";
    const java = platform === "win32" ? `${runtime}/bin/java.exe` : `${runtime}/bin/java`;
    for (const relative of ["bundle-input/backend/linkssh-backend.jar", java, `${runtime}/release`, `${runtime}/lib/modules`]) {
        const candidate = path.join(plan.tauriRoot, relative);
        let file;
        try {
            file = statSync(candidate);
        } catch {
            throw new Error(`Missing bundled package input: ${relative}`);
        }
        assert.ok(file.isFile() && file.size > 0, `Invalid bundled package input: ${relative}`);
    }

    const release = readFileSync(path.join(plan.tauriRoot, runtime, "release"), "utf8");
    const version = /^JAVA_VERSION="([^"]+)"/m.exec(release)?.[1] ?? "";
    assert.match(version, /^21(?:[.+-]|$)/, "Bundled runtime must be Java 21");

    const descriptor = openSync(path.join(plan.tauriRoot, "bundle-input/backend/linkssh-backend.jar"), "r");
    try {
        const signature = Buffer.alloc(4);
        assert.equal(readSync(descriptor, signature, 0, 4, 0), 4, "Backend JAR is truncated");
        assert.ok(signature.equals(Buffer.from([0x50, 0x4b, 0x03, 0x04])), "Backend input must be a JAR archive");
    } finally {
        closeSync(descriptor);
    }
}

/** 只允许不改变交付类型、资源和目标平台的附加参数。 */
export function packageArguments(plan, extra) {
    assert.ok(extra.every(argument => ["--debug", "--no-bundle", "--ci"].includes(argument)),
        "Only --debug, --no-bundle and --ci may be passed to the controlled packaging entry");
    return [...plan.args, ...extra];
}

function main() {
    const [variant, ...extra] = process.argv.slice(2);
    if (variant === "check") {
        assert.equal(extra.length, 0, "Configuration checks do not accept build overrides");
        for (const selected of ["bundled", "client"]) {
            const plan = loadPackagePlan(selected);
            console.log(`${selected}: configuration verified; target=${path.relative(desktopRoot, plan.targetDirectory)}`);
        }
        return;
    }

    const plan = loadPackagePlan(variant);
    const args = packageArguments(plan, extra);
    verifyPackageInputs(plan);
    const environment = {...process.env};
    delete environment.TAURI_CONFIG;
    delete environment.CARGO_FEATURE_BUNDLED_BACKEND;
    environment.LINKSSH_PACKAGE_VARIANT = variant;
    environment.CARGO_TARGET_DIR = plan.targetDirectory;

    const cli = path.join(desktopRoot, "node_modules/@tauri-apps/cli/tauri.js");
    const result = spawnSync(process.execPath, [cli, ...args], {
        cwd: desktopRoot,
        env: environment,
        stdio: "inherit",
        shell: false,
    });
    if (result.error) {
        throw result.error;
    }
    process.exitCode = result.status ?? 1;
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
    try {
        main();
    } catch (error) {
        console.error(`Desktop packaging refused: ${error.message}`);
        process.exitCode = 1;
    }
}
