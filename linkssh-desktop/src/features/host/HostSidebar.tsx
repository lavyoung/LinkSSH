import {CirclePlus, Pencil, RefreshCw, Search, Server} from "lucide-react";
import {useEffect, useState} from "react";
import {useTranslation} from "react-i18next";
import {HostConfigurationDialog, type HostEditorTarget,} from "./HostConfigurationDialog";
import {useHostSelectionStore} from "./host.store";
import {useLocalApiSessionStore} from "../../app/api/local-api-session.store";
import {HostKeyTrustAction} from "./HostKeyTrustAction.tsx";
import {HostPasswordConfigurationDialog} from "./HostPasswordConfigurationDialog.tsx";
import {SshConnectionStatus} from "../execution/SshConnectionStatus";
import {SshSessionControls} from "../execution/SshSessionControls";
import {HostDeletionDialog} from "./HostDeletionDialog.tsx";
import {HostItem} from "./host.types.ts";

/**
 * 展示真实主机列表并提供配置新增、编辑入口。
 *
 * @returns 主机侧栏
 */
export function HostSidebar() {
    const {t} = useTranslation();
    const rejected = useLocalApiSessionStore((state) => state.rejected);
    const [search, setSearch] = useState("");
    const [editor, setEditor] = useState<HostEditorTarget>();
    const [passwordHostId, setPasswordHostId] = useState<string>();
    const [deletionHost, setDeletionHost] = useState<HostItem>();

    const hosts = useHostSelectionStore((state) => state.hosts);
    const selectedHostId = useHostSelectionStore(
        (state) => state.selectedHostId,
    );
    const loadState = useHostSelectionStore((state) => state.loadState);
    const loadHosts = useHostSelectionStore((state) => state.loadHosts);
    const selectHost = useHostSelectionStore((state) => state.selectHost);

    useEffect(() => {
        if (!rejected) {
            void loadHosts();
        }
    }, [loadHosts, rejected]);

    const selectedHost = hosts.find((host) => host.id === selectedHostId);
    const loading = loadState.status === "loading";
    const keyword = search.trim().toLowerCase();
    const filteredHosts = hosts.filter((host) =>
        `${host.name} ${host.address} ${host.username}`
            .toLowerCase()
            .includes(keyword),
    );

    let errorMessage: string | undefined;

    if (!rejected && loadState.status === "error") {
        errorMessage =
            loadState.httpStatus === undefined
                ? t("sidebar.hosts.loadFailed")
                : t("sidebar.hosts.httpFailed", {
                    status: loadState.httpStatus,
                });
    }

    let footerMessage = t("sidebar.hosts.loading");

    if (rejected) {
        footerMessage = t("localApiSession.title");
    } else if (loadState.status === "ready") {
        footerMessage = t("sidebar.hosts.loaded");
    } else if (loadState.status === "error") {
        footerMessage = t("sidebar.hosts.loadFailed");
    }

    /**
     * 保存成功后关闭弹窗，刷新列表并选择已保存主机。
     *
     * 刷新失败由列表状态提示，不重新提交保存请求。
     *
     * @param hostId 本次成功保存的主机标识
     */
    function handleSaved(hostId: string): void {
        setEditor(undefined);
        setSearch("");

        void loadHosts().then(() => selectHost(hostId));
    }

    /**
     * 密码保存成功后关闭弹窗并刷新配置。
     * 不重放保存，也不把主机标记为已连接。
     */
    function handlePasswordSaved(): void {
        setPasswordHostId(undefined);
        void loadHosts();
    }

    return (
        <section
            aria-label={t("activity.hosts")}
            aria-busy={loading}
            className="flex h-full min-h-0 flex-col bg-sidebar text-sidebar-foreground"
        >
            <header className="flex h-12 shrink-0 items-center gap-2 border-b border-sidebar-border px-3">
                <Server className="size-4 text-muted-foreground" aria-hidden="true"/>
                <h2 className="text-xs font-bold uppercase tracking-wider">
                    {t("activity.hosts")}
                </h2>

                <button
                    type="button"
                    disabled={loading || rejected}
                    onClick={() => void loadHosts()}
                    aria-label={t("sidebar.hosts.refresh")}
                    title={t("sidebar.hosts.refresh")}
                    className="ml-auto flex size-8 items-center justify-center rounded-md text-muted-foreground hover:bg-sidebar-accent disabled:opacity-50"
                >
                    <RefreshCw
                        aria-hidden="true"
                        className={`size-4 ${loading ? "animate-spin" : ""}`}
                    />
                </button>

                <button
                    type="button"
                    disabled={loading || rejected || !selectedHostId}
                    onClick={() => {
                        setEditor({mode: "edit", hostId: selectedHostId});
                    }}
                    aria-label={t("hostEditor.editSelected")}
                    title={t("hostEditor.editSelected")}
                    className="flex size-8 items-center justify-center rounded-md text-muted-foreground hover:bg-sidebar-accent disabled:opacity-50"
                >
                    <Pencil className="size-4" aria-hidden="true"/>
                </button>

                <button
                    type="button"
                    disabled={loading || rejected}
                    onClick={() => setEditor({mode: "create"})}
                    aria-label={t("sidebar.hosts.add")}
                    title={t("sidebar.hosts.add")}
                    className="flex size-8 items-center justify-center rounded-md text-muted-foreground hover:bg-sidebar-accent disabled:opacity-50"
                >
                    <CirclePlus className="size-4" aria-hidden="true"/>
                </button>
            </header>

            <div className="shrink-0 border-b border-sidebar-border p-3">
                <label className="relative block">
                    <span className="sr-only">{t("sidebar.hosts.search")}</span>
                    <Search
                        className="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-muted-foreground"
                        aria-hidden="true"
                    />
                    <input
                        type="search"
                        value={search}
                        onChange={(event) => setSearch(event.target.value)}
                        placeholder={t("sidebar.hosts.search")}
                        className="h-9 w-full rounded-md border border-input bg-background pl-9 pr-3 text-sm outline-none focus-visible:ring-2 focus-visible:ring-ring/40"
                    />
                </label>
            </div>

            <div className="min-h-0 flex-1 overflow-y-auto px-3 py-4">
                <div className="mb-3 flex items-center justify-between px-1 text-xs text-muted-foreground">
                    <span>{t("sidebar.hosts.groups")}</span>
                    <span>{hosts.length}</span>
                </div>

                {errorMessage && (
                    <p role="alert" className="mb-3 rounded-md border border-border p-3 text-xs text-muted-foreground">
                        {errorMessage}
                    </p>
                )}

                {loading && hosts.length === 0 && (
                    <p role="status" className="p-3 text-sm text-muted-foreground">
                        {t("sidebar.hosts.loading")}
                    </p>
                )}

                {loadState.status === "ready" && hosts.length === 0 && (
                    <p className="p-3 text-sm text-muted-foreground">
                        {t("sidebar.hosts.empty")}
                    </p>
                )}

                {hosts.length > 0 && filteredHosts.length === 0 && (
                    <p className="p-3 text-sm text-muted-foreground">
                        {t("sidebar.hosts.noMatches")}
                    </p>
                )}

                <div className="space-y-1">
                    {filteredHosts.map((host) => {
                        const selected = host.id === selectedHostId;

                        return (
                            <button
                                key={host.id}
                                type="button"
                                aria-pressed={selected}
                                onClick={() => selectHost(host.id)}
                                className={[
                                    "flex h-[46px] w-full items-center gap-3 rounded-lg px-3 text-left transition-colors",
                                    selected
                                        ? "bg-sidebar-accent font-bold text-sidebar-accent-foreground"
                                        : "font-semibold text-muted-foreground hover:bg-sidebar-accent/70",
                                ].join(" ")}
                            >
                                <Server className="size-5 shrink-0" aria-hidden="true"/>

                                <span className="min-w-0 flex-1">
                                    <span className="block truncate text-sm">
                                        {host.name}
                                    </span>
                                    <span className="block truncate text-xs font-normal text-muted-foreground">
                                        {host.address}
                                    </span>
                                </span>

                                <SshConnectionStatus hostId={host.id} compact/>
                            </button>
                        );
                    })}
                </div>
            </div>

            {selectedHost && !editor && !passwordHostId && !deletionHost && (
                <div className="shrink-0 space-y-2 border-t border-sidebar-border p-3">
                    <SshSessionControls
                        hostId={selectedHost.id}
                        disabled={loading}
                    />
                    <button
                        type="button"
                        disabled={loading || rejected}
                        onClick={() => setPasswordHostId(selectedHost.id)}
                        className="w-full rounded-md border border-border px-3 py-2 text-sm hover:bg-accent disabled:opacity-50"
                    >
                        {t("credential.configure")}
                    </button>

                    <HostKeyTrustAction
                        key={JSON.stringify([
                            selectedHost.id,
                            selectedHost.address,
                            selectedHost.username,
                        ])}
                        hostId={selectedHost.id}
                        onTrusted={() => void loadHosts()}
                    />
                    <button
                        type="button"
                        disabled={loading || rejected}
                        onClick={() => setDeletionHost(selectedHost)}
                        className="w-full rounded-md border border-destructive/40 px-3 py-2 text-sm text-destructive hover:bg-destructive/10 disabled:opacity-50"
                    >
                        {t("hostDelete.action")}
                    </button>
                </div>
            )}

            <footer className="shrink-0 border-t border-sidebar-border p-3 text-xs text-muted-foreground">
                {footerMessage}
            </footer>

            {editor && (
                <HostConfigurationDialog
                    key={editor.mode === "edit" ? editor.hostId : "create"}
                    target={editor}
                    onSaved={handleSaved}
                    onClose={() => setEditor(undefined)}
                />
            )}

            {deletionHost && (
                <HostDeletionDialog
                    key={deletionHost.id}
                    host={deletionHost}
                    onClose={(refreshRequired) => {
                        setDeletionHost(undefined);

                        if (refreshRequired) {
                            void loadHosts();
                        }
                    }}
                />
            )}

            {passwordHostId && (
                <HostPasswordConfigurationDialog
                    key={passwordHostId}
                    hostId={passwordHostId}
                    onSaved={handlePasswordSaved}
                    onClose={() => setPasswordHostId(undefined)}
                />
            )}
        </section>
    );
}
