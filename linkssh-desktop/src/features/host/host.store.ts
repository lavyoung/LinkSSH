import { create } from "zustand";
import { ApiError } from "../../app/api/request";
import { getHosts } from "./host.api";
import type { HostResponse } from "./host.api";
import type { HostItem } from "./host.types";

/** 列表请求状态；失败时仅保存安全的 HTTP 状态。 */
type HostLoadState =
    | { status: "idle" | "loading" | "ready" }
    | { status: "error"; httpStatus?: number };

interface HostSelectionState {
    hosts: HostItem[];
    selectedHostId: string;
    loadState: HostLoadState;
    loadHosts: () => Promise<void>;
    selectHost: (hostId: string) => void;
}

/** 配置列表不代表 SSH 已连接，初始状态统一为未连接。 */
function toHostItem(host: HostResponse): HostItem {
    const hostname =
        host.hostname.includes(":") && !host.hostname.startsWith("[")
            ? `[${host.hostname}]`
            : host.hostname;

    return {
        id: host.hostId,
        name: host.displayName,
        address: `${hostname}:${host.port}`,
        username: host.username,
        status: "offline",
    };
}

/** 主机列表和选择只保存在内存中，持久化由 Java 后端负责。 */
export const useHostSelectionStore = create<HostSelectionState>()(
    (set, get) => ({
        hosts: [],
        selectedHostId: "",
        loadState: { status: "idle" },

        loadHosts: async () => {
            if (get().loadState.status === "loading") {
                return;
            }

            set({ loadState: { status: "loading" } });

            try {
                const response = await getHosts();
                const hosts = response.map(toHostItem);

                set((state) => ({
                    hosts,
                    selectedHostId: hosts.some(
                        (host) => host.id === state.selectedHostId,
                    )
                        ? state.selectedHostId
                        : (hosts[0]?.id ?? ""),
                    loadState: { status: "ready" },
                }));
            } catch (error) {
                set({
                    loadState: {
                        status: "error",
                        httpStatus:
                            error instanceof ApiError
                                ? error.status
                                : undefined,
                    },
                });
            }
        },

        selectHost: (hostId) => {
            if (!get().hosts.some((host) => host.id === hostId)) {
                return;
            }

            set({ selectedHostId: hostId });
        },
    }),
);

/** 返回列表中的现有对象，供各视图订阅同一主机选择。 */
export function useSelectedHost(): HostItem | undefined {
    return useHostSelectionStore((state) =>
        state.hosts.find((host) => host.id === state.selectedHostId),
    );
}
