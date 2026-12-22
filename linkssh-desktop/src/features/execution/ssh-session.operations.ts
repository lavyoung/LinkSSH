import {create} from "zustand";
import {ApiError} from "../../app/api/request";
import {assertLocalApiSessionUsable, LocalApiSessionRejectedError,} from "../../app/api/local-api-session.store";
import {connectSshSession, disconnectSshSession, getSshSession,} from "./ssh-session.api";
import {useSshSessionStore} from "./ssh-session.store";

/** 客户端操作阶段，不冒充服务端会话生命周期。 */
export type SshOperationKind = "connect" | "refresh" | "disconnect";

/** 只保存操作状态和安全错误信息，不持有密码或原始异常。 */
export interface SshSessionOperation {
    readonly kind: SshOperationKind;
    readonly pending: boolean;
    readonly failure?: {
        readonly code?: string;
        readonly outcomeUnknown: boolean;
    };
}

interface SshSessionOperations {
    /** 每台主机当前或最近一次操作。 */
    operationsByHost: Readonly<
        Partial<Record<string, SshSessionOperation>>
    >;

    /** 已有会话、正在操作或连接结果未知时，不重复发起连接。 */
    connect: (hostId: string) => Promise<void>;

    /** 显式查询已知会话，确认不存在或已断开时清理记录。 */
    refresh: (hostId: string) => Promise<void>;

    /** 显式断开，失败时保留会话标识供核对。 */
    disconnect: (hostId: string) => Promise<void>;
}

/**
 * 当前协议明确拒绝请求或报告认证、主机校验失败的分支。
 *
 * 仅用于表达本次连接是否仍需核对，不触发自动重试。
 */
const DEFINITE_CONNECTION_REJECTIONS = new Set([
    "REQUEST.INVALID",
    "REQUEST.BODY_INVALID",
    "REQUEST.BODY_TOO_LARGE",
    "LOCAL_API.UNAUTHORIZED",
    "LOCAL_API.REQUEST_REJECTED",
    "EXECUTION.SESSION_BUSY",
    "HOST.NOT_FOUND",
    "EXECUTION.CONFIGURATION_REQUIRED",
    "EXECUTION.CREDENTIAL_UNAVAILABLE",
    "EXECUTION.HOST_KEY_MISMATCH",
    "EXECUTION.AUTHENTICATION_FAILED",
]);

/**
 * 为所有组件集中编排 SSH 操作。
 *
 * 每台主机同步防重入，结果写入独立会话 Store，
 * 不因发起请求的组件卸载而丢失已返回的会话。
 *
 * 方法完成只表示处理结束，成功或失败由操作状态和会话记录表达。
 */
export const useSshSessionOperations =
    create<SshSessionOperations>()((set, get) => {

        /**
         * 执行共享的去重和失败处理流程，不自动重试。
         *
         * @param hostId 主机配置标识
         * @param kind 本次客户端操作
         * @param task 网络请求及成功结果处理
         * @param sessionId 已知运行标识，失败时仍保留
         */
        async function run(
            hostId: string,
            kind: SshOperationKind,
            task: () => Promise<void>,
            sessionId?: string,
        ): Promise<void> {
            if (get().operationsByHost[hostId]?.pending) {
                return;
            }

            set((state) => ({
                operationsByHost: {
                    ...state.operationsByHost,
                    [hostId]: {kind, pending: true},
                },
            }));

            let failure: SshSessionOperation["failure"];

            try {
                assertLocalApiSessionUsable();
                await task();
            } catch (error: unknown) {
                if (sessionId) {
                    useSshSessionStore.getState()
                        .markUnverified(hostId, sessionId);
                }

                const code = error instanceof ApiError
                    ? error.code
                    : undefined;

                const definitelyRejected =
                    error instanceof LocalApiSessionRejectedError ||
                    (
                        error instanceof ApiError &&
                        code !== undefined &&
                        DEFINITE_CONNECTION_REJECTIONS.has(code)
                    );

                failure = {
                    code,
                    outcomeUnknown:
                        kind !== "refresh" && !definitelyRejected,
                };
            } finally {
                set((state) => ({
                    operationsByHost: {
                        ...state.operationsByHost,
                        [hostId]: {kind, pending: false, failure},
                    },
                }));
            }
        }

        return {
            operationsByHost: {},

            connect: async (hostId) => {
                const previous = get().operationsByHost[hostId];

                if (
                    useSshSessionStore.getState().sessionsByHost[hostId] ||
                    (
                        previous?.kind === "connect" &&
                        previous.failure?.outcomeUnknown
                    )
                ) {
                    return;
                }

                await run(hostId, "connect", async () => {
                    const session = await connectSshSession(hostId);

                    if (!session.sessionId || session.status !== "CONNECTED") {
                        throw new Error("Unexpected SSH connection response");
                    }

                    useSshSessionStore.getState()
                        .registerSession(hostId, session);
                });
            },

            refresh: async (hostId) => {
                const tracked =
                    useSshSessionStore.getState().sessionsByHost[hostId];

                if (!tracked) {
                    return;
                }

                const sessionId = tracked.session.sessionId;

                await run(hostId, "refresh", async () => {
                    try {
                        const session = await getSshSession(sessionId);

                        if (session.sessionId !== sessionId) {
                            throw new Error("Unexpected SSH session response");
                        }

                        if (session.status === "DISCONNECTED") {
                            useSshSessionStore.getState()
                                .removeSession(hostId, sessionId);
                        } else {
                            useSshSessionStore.getState()
                                .updateSession(hostId, session);
                        }
                    } catch (error: unknown) {
                        if (
                            error instanceof ApiError &&
                            error.status === 404 &&
                            error.code === "EXECUTION.SESSION_NOT_FOUND"
                        ) {
                            useSshSessionStore.getState()
                                .removeSession(hostId, sessionId);
                        } else {
                            throw error;
                        }
                    }
                }, sessionId);
            },

            disconnect: async (hostId) => {
                const tracked =
                    useSshSessionStore.getState().sessionsByHost[hostId];

                if (!tracked) {
                    return;
                }

                const sessionId = tracked.session.sessionId;

                await run(hostId, "disconnect", async () => {
                    await disconnectSshSession(sessionId);

                    useSshSessionStore.getState()
                        .removeSession(hostId, sessionId);
                }, sessionId);
            },
        };
    });
