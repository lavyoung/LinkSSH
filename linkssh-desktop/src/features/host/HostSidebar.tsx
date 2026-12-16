import { CirclePlus, RefreshCw, Search, Server } from "lucide-react";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { useHostSelectionStore } from "./host.store";

export function HostSidebar() {
    const { t } = useTranslation();
    const [search, setSearch] = useState("");

    const hosts = useHostSelectionStore((state) => state.hosts);
    const selectedHostId = useHostSelectionStore(
        (state) => state.selectedHostId,
    );
    const loadState = useHostSelectionStore((state) => state.loadState);
    const loadHosts = useHostSelectionStore((state) => state.loadHosts);
    const selectHost = useHostSelectionStore((state) => state.selectHost);

    useEffect(() => {
        void loadHosts();
    }, [loadHosts]);

    const loading = loadState.status === "loading";
    const keyword = search.trim().toLowerCase();
    const filteredHosts = hosts.filter((host) =>
        `${host.name} ${host.address} ${host.username}`
            .toLowerCase()
            .includes(keyword),
    );

    let errorMessage: string | undefined;
    if (loadState.status === "error") {
        errorMessage =
            loadState.httpStatus === undefined
                ? t("sidebar.hosts.loadFailed")
                : t("sidebar.hosts.httpFailed", {
                      status: loadState.httpStatus,
                  });
    }

    let footerMessage = t("sidebar.hosts.loading");
    if (loadState.status === "ready") {
        footerMessage = t("sidebar.hosts.loaded");
    } else if (loadState.status === "error") {
        footerMessage = t("sidebar.hosts.loadFailed");
    }

    return (
        <section
            aria-label={t("activity.hosts")}
            aria-busy={loading}
            className="flex h-full min-h-0 flex-col bg-sidebar text-sidebar-foreground"
        >
            <header className="flex h-12 shrink-0 items-center gap-2 border-b border-sidebar-border px-3">
                <Server className="size-4 text-muted-foreground" aria-hidden="true" />
                <h2 className="text-xs font-bold uppercase tracking-wider">
                    {t("activity.hosts")}
                </h2>

                <button
                    type="button"
                    disabled={loading}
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
                    disabled
                    type="button"
                    aria-label={t("sidebar.hosts.add")}
                    title={t("header.addConnectionUnavailable")}
                    className="flex size-8 items-center justify-center rounded-md text-muted-foreground disabled:cursor-not-allowed disabled:opacity-50"
                >
                    <CirclePlus className="size-4" aria-hidden="true" />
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
                    <p
                        role="alert"
                        className="mb-3 rounded-md border border-border p-3 text-xs text-muted-foreground"
                    >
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
                        const connected = host.status === "online";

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
                                <Server className="size-5 shrink-0" aria-hidden="true" />
                                <span className="min-w-0 flex-1">
                                    <span className="block truncate text-sm">{host.name}</span>
                                    <span className="block truncate text-xs font-normal text-muted-foreground">
                                        {host.address}
                                    </span>
                                </span>

                                <span
                                    role="img"
                                    aria-label={t(
                                        connected ? "sidebar.hosts.online" : "sidebar.hosts.offline",
                                    )}
                                    title={t(
                                        connected ? "sidebar.hosts.online" : "sidebar.hosts.offline",
                                    )}
                                    className={[
                                        "size-2 shrink-0 rounded-full",
                                        connected ? "bg-emerald-500" : "bg-muted-foreground/40",
                                    ].join(" ")}
                                />
                            </button>
                        );
                    })}
                </div>
            </div>

            <footer className="shrink-0 border-t border-sidebar-border p-3 text-xs text-muted-foreground">
                {footerMessage}
            </footer>
        </section>
    );
}
