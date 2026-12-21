import {useLocalApiSessionStore} from "../../app/api/local-api-session.store";
import type {SshSessionStatus} from "./ssh-session.api";
import {type SshSessionOperation, useSshSessionOperations,} from "./ssh-session.operations";
import {type TrackedSshSession, useSshSessionStore,} from "./ssh-session.store";

/** UI 观察状态；UNKNOWN 表示不能继续相信上次的服务端状态。 */
export type SshConnectionState = SshSessionStatus | "UNKNOWN";

/**
 * 合并最近的服务端快照、客户端操作阶段和认证可用性。
 *
 * 不修改会话，不发请求；没有记录不证明服务端不存在其他会话。
 *
 * @param tracked 当前客户端追踪的会话
 * @param operation 当前或最近一次操作
 * @param rejected 本地 API 认证是否已明确失效
 * @returns 供所有视图使用的统一观察状态
 */
export function getSshConnectionState(
    tracked: TrackedSshSession | undefined,
    operation: SshSessionOperation | undefined,
    rejected: boolean,
): SshConnectionState {
    if (
        rejected &&
        (tracked || operation?.pending || operation?.failure?.outcomeUnknown)
    ) {
        return "UNKNOWN";
    }

    if (operation?.pending && operation.kind === "connect") {
        return "CONNECTING";
    }

    if (operation?.pending && operation.kind === "disconnect") {
        return "DISCONNECTING";
    }

    if (tracked) {
        return tracked.statusVerified
            ? tracked.session.status
            : "UNKNOWN";
    }

    if (operation?.failure) {
        return operation.failure.outcomeUnknown ? "UNKNOWN" : "FAILED";
    }

    return "DISCONNECTED";
}

/**
 * 订阅某台主机的观察状态，不向配置列表回写在线字段。
 *
 * @param hostId 当前主机标识；尚未选择时允许缺失
 * @returns 最近一次已知状态，非持续探活结果
 */
export function useSshConnectionState(
    hostId: string | undefined,
): SshConnectionState {
    const tracked = useSshSessionStore((state) =>
        hostId ? state.sessionsByHost[hostId] : undefined,
    );
    const operation = useSshSessionOperations((state) =>
        hostId ? state.operationsByHost[hostId] : undefined,
    );
    const rejected = useLocalApiSessionStore((state) => state.rejected);

    return getSshConnectionState(tracked, operation, rejected);
}
