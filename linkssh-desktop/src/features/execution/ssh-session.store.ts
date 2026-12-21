import {create} from "zustand";
import type {SshSessionResponse} from "./ssh-session.api";

/** 已知运行会话及其状态确认情况，不包含配置或秘密。 */
export interface TrackedSshSession {
    /** 来自后端连接或查询的运行标识和状态。 */
    readonly session: Readonly<SshSessionResponse>;

    /** false 表示状态待核对，不能直接按旧状态显示在线。 */
    readonly statusVerified: boolean;
}

interface SshSessionState {
    /** 每台主机当前追踪的运行会话，仅保存在内存中。 */
    sessionsByHost: Readonly<Partial<Record<string, TrackedSshSession>>>;

    /** 后端连接成功后登记，不能在请求发出前调用。 */
    registerSession: (hostId: string, session: SshSessionResponse) => void;

    /** 查询成功后更新，只接受当前追踪会话的结果。 */
    updateSession: (hostId: string, session: SshSessionResponse) => void;

    /** 无法确认状态时保留会话标识，以便继续查询或断开。 */
    markUnverified: (hostId: string, sessionId: string) => void;

    /** 后端确认已结束或不存在后，移除对应记录。 */
    removeSession: (hostId: string, sessionId: string) => void;
}

/**
 * 复制明确的协议字段，避免持有调用方的可变响应对象。
 *
 * @param response 后端已返回的会话状态
 * @returns 独立的、已确认的运行快照
 */
function snapshot(response: SshSessionResponse): TrackedSshSession {
    return {
        session: {
            sessionId: response.sessionId,
            status: response.status,
        },
        statusVerified: true,
    };
}

/**
 * 当前客户端的运行会话记录。
 *
 * 与主机配置 Store 分离，不使用 persist。
 * 只记录观察结果，不发请求，不自动连接、重连或删除后端会话。
 */
export const useSshSessionStore = create<SshSessionState>()((set) => ({
    sessionsByHost: {},

    registerSession: (hostId, response) => {
        set((state) => ({
            sessionsByHost: {
                ...state.sessionsByHost,
                [hostId]: snapshot(response),
            },
        }));
    },

    updateSession: (hostId, response) => {
        set((state) => {
            if (
                state.sessionsByHost[hostId]?.session.sessionId !==
                response.sessionId
            ) {
                return state;
            }

            return {
                sessionsByHost: {
                    ...state.sessionsByHost,
                    [hostId]: snapshot(response),
                },
            };
        });
    },

    markUnverified: (hostId, sessionId) => {
        set((state) => {
            const tracked = state.sessionsByHost[hostId];

            if (
                !tracked ||
                tracked.session.sessionId !== sessionId ||
                !tracked.statusVerified
            ) {
                return state;
            }

            return {
                sessionsByHost: {
                    ...state.sessionsByHost,
                    [hostId]: {
                        ...tracked,
                        statusVerified: false,
                    },
                },
            };
        });
    },

    removeSession: (hostId, sessionId) => {
        set((state) => {
            if (
                state.sessionsByHost[hostId]?.session.sessionId !== sessionId
            ) {
                return state;
            }

            const sessionsByHost = {...state.sessionsByHost};
            delete sessionsByHost[hostId];

            return {sessionsByHost};
        });
    },
}));

/**
 * 为侧栏、顶部栏和终端提供同一份运行记录。
 *
 * @param hostId 主机配置 UUID
 * @returns 当前追踪会话；没有记录不证明服务端没有其他会话
 */
export function useHostSshSession(
    hostId: string,
): TrackedSshSession | undefined {
    return useSshSessionStore((state) => state.sessionsByHost[hostId]);
}
