import { Copy, Maximize2, MoreHorizontal, SquareTerminal } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useSelectedHost } from "../host/host.store";
import {
    TERMINAL_FONT_STACKS,
    useTerminalPreferencesStore,
} from "./terminal-preferences.store";

export function TerminalPanel() {
    const { t } = useTranslation();
    const selectedHost = useSelectedHost();
    const fontFamily = useTerminalPreferencesStore((state) => state.fontFamily);
    const fontSize = useTerminalPreferencesStore((state) => state.fontSize);

    if (!selectedHost) {
        return (
            <section className="flex items-center justify-center rounded-xl border border-border bg-card text-sm text-muted-foreground">
                {t("terminal.noHost")}
            </section>
        );
    }

    const connected = selectedHost.status === "online";

    return (
        <section
            aria-label={t("terminal.workspace")}
            className="flex min-w-0 flex-col overflow-hidden rounded-xl border border-border bg-card text-card-foreground shadow-sm"
        >
            <header className="flex h-12 shrink-0 items-center border-b border-border px-3">
                <div className="flex min-w-0 items-center gap-2">
                    <SquareTerminal className="size-4 shrink-0" aria-hidden="true" />
                    <span className="truncate text-sm font-semibold">{selectedHost.name}</span>
                    <span
                        role="img"
                        aria-label={t(connected ? "terminal.connected" : "terminal.offline")}
                        title={t(connected ? "terminal.connected" : "terminal.offline")}
                        className={[
                            "size-2 shrink-0 rounded-full",
                            connected ? "bg-terminal-success" : "bg-terminal-muted/50",
                        ].join(" ")}
                    />
                </div>

                <div className="ml-auto flex items-center gap-1">
                    <button
                        disabled
                        type="button"
                        aria-label={t("terminal.copy")}
                        title={t("terminal.unavailable")}
                        className="flex size-8 items-center justify-center text-muted-foreground disabled:opacity-40"
                    >
                        <Copy className="size-4" aria-hidden="true" />
                    </button>
                    <button
                        disabled
                        type="button"
                        aria-label={t("terminal.maximize")}
                        title={t("terminal.unavailable")}
                        className="flex size-8 items-center justify-center text-muted-foreground disabled:opacity-40"
                    >
                        <Maximize2 className="size-4" aria-hidden="true" />
                    </button>
                    <button
                        disabled
                        type="button"
                        aria-label={t("terminal.more")}
                        title={t("terminal.unavailable")}
                        className="flex size-8 items-center justify-center text-muted-foreground disabled:opacity-40"
                    >
                        <MoreHorizontal className="size-4" aria-hidden="true" />
                    </button>
                </div>
            </header>

            <div
                className="flex min-h-0 flex-1 items-center justify-center overflow-auto bg-terminal-background p-5 text-terminal-foreground"
                style={{
                    fontFamily: TERMINAL_FONT_STACKS[fontFamily],
                    fontSize: `${fontSize}px`,
                }}
            >
                <div className="text-center">
                    <p className="font-semibold">
                        {connected
                            ? t("terminal.connected")
                            : t("terminal.offlineTitle", { name: selectedHost.name })}
                    </p>
                    <p className="mt-2 text-sm text-terminal-muted">
                        {connected ? t("terminal.unavailable") : t("terminal.offlineDescription")}
                    </p>
                </div>
            </div>
        </section>
    );
}
