import {useEffect, useRef, useState} from "react";
import {useTranslation} from "react-i18next";
import {ApiError} from "../../app/api/request";
import {useLocalApiSessionStore} from "../../app/api/local-api-session.store";
import {confirmHostKey, type HostKeyChallengeResponse, probeHostKey,} from "./host-key.api";
import {HostKeyConfirmationDialog} from "./HostKeyConfirmationDialog";

/** 只保存操作阶段和稳定错误码，不保留原始错误。 */
type TrustFailure = {
    stage: "probe" | "confirm";
    code?: string;
};

/** 确认失败后保留展示信息，但禁止重放本次确认。 */
type TrustState =
    | { status: "idle" | "probing" | "trusted" }
    | {
    status: "ready" | "confirming";
    challenge: HostKeyChallengeResponse;
}
    | {
    status: "failed";
    failure: TrustFailure;
    challenge?: HostKeyChallengeResponse;
};

/** 同步防重入，并隔离取消后的旧异步结果。 */
type ActiveOperation =
    | { kind: "probe"; controller: AbortController }
    | { kind: "confirm" };

interface HostKeyTrustActionProps {
    /** 当前主机，目标变化时由父组件重新挂载。 */
    hostId: string;

    /** 确认成功或后端报告已有信任时，通知父组件刷新。 */
    onTrusted: (hostId: string) => void;
}

/**
 * 编排用户明确触发的主机身份探测和确认。
 *
 * 不自动探测、不重放确认，也不修改 SSH 在线状态。
 *
 * @param props 固定目标主机与刷新通知
 * @returns 操作按钮、状态提示和确认弹窗
 */
export function HostKeyTrustAction({
                                       hostId,
                                       onTrusted,
                                   }: HostKeyTrustActionProps) {
    const {t} = useTranslation();
    const rejected = useLocalApiSessionStore((value) => value.rejected);
    const [state, setState] = useState<TrustState>({status: "idle"});
    const mounted = useRef(false);
    const active = useRef<ActiveOperation | null>(null);

    useEffect(() => {
        mounted.current = true;
        return () => {
            mounted.current = false;
            if (active.current?.kind === "probe") {
                active.current.controller.abort();
            }
        };
    }, []);

    /** 探测可取消，迟到结果不得覆盖后来的状态。 */
    async function beginProbe(): Promise<void> {
        if (active.current || useLocalApiSessionStore.getState().rejected) {
            return;
        }

        const controller = new AbortController();
        const operation: ActiveOperation = {kind: "probe", controller};
        active.current = operation;
        setState({status: "probing"});
        let trusted = false;

        try {
            const challenge = await probeHostKey(hostId, controller.signal);
            if (mounted.current && !controller.signal.aborted) {
                setState(
                    challenge.hostId === hostId
                        ? {status: "ready", challenge}
                        : {status: "failed", failure: {stage: "probe"}},
                );
            }
        } catch (error: unknown) {
            if (mounted.current && !controller.signal.aborted) {
                if (
                    error instanceof ApiError &&
                    error.code === "EXECUTION.HOST_ALREADY_TRUSTED"
                ) {
                    trusted = true;
                } else {
                    setState({
                        status: "failed",
                        failure: {
                            stage: "probe",
                            code: error instanceof ApiError
                                ? error.code
                                : undefined,
                        },
                    });
                }
            }
        } finally {
            if (active.current === operation) {
                active.current = null;
            }
        }

        if (trusted && mounted.current) {
            setState({status: "trusted"});
            onTrusted(hostId);
        }
    }

    /** 取消客户端等待，不提交信任。 */
    function cancelProbe(): void {
        const operation = active.current;
        if (operation?.kind === "probe") {
            operation.controller.abort();
            active.current = null;
            setState({status: "idle"});
        }
    }

    /**
     * 只提交当前展示的结果，失败后须关闭并重新检查。
     *
     * @param challenge 用户明确核对的探测快照
     */
    async function saveTrust(
        challenge: Readonly<HostKeyChallengeResponse>,
    ): Promise<void> {
        if (
            active.current ||
            useLocalApiSessionStore.getState().rejected ||
            state.status !== "ready" ||
            challenge.hostId !== hostId ||
            challenge.confirmationId !== state.challenge.confirmationId
        ) {
            return;
        }

        const operation: ActiveOperation = {kind: "confirm"};
        active.current = operation;
        setState({status: "confirming", challenge});
        let trusted = false;

        try {
            await confirmHostKey(challenge);
            trusted = true;
        } catch (error: unknown) {
            if (mounted.current) {
                setState({
                    status: "failed",
                    challenge,
                    failure: {
                        stage: "confirm",
                        code: error instanceof ApiError
                            ? error.code
                            : undefined,
                    },
                });
            }
        } finally {
            if (active.current === operation) {
                active.current = null;
            }
        }

        if (trusted && mounted.current) {
            setState({status: "trusted"});
            onTrusted(hostId);
        }
    }

    /** 保存期间保持弹窗，其余关闭操作释放探测快照。 */
    function closeDialog(): void {
        if (!active.current) {
            setState({status: "idle"});
        }
    }

    /**
     * 根据稳定错误码选择受控提示。
     *
     * @param failure 安全失败分类
     * @returns 当前语言的提示
     */
    function failureMessage(failure: TrustFailure): string {
        switch (failure.code) {
            case "HOST.NOT_FOUND":
                return t("hostEditor.notFound");
            case "EXECUTION.HOST_KEY_ENDPOINT_CHANGED":
                return t("hostKey.endpointChanged");
            case "EXECUTION.HOST_KEY_CONFIRMATION_INVALID":
                return t("hostKey.confirmationInvalid");
            case "EXECUTION.HOST_KEY_CONFLICT":
                return t("hostKey.conflict");
            case "EXECUTION.HOST_KEY_PROBE_BUSY":
                return t("hostKey.busy");
            default:
                return t(
                    failure.stage === "confirm"
                        ? "hostKey.confirmFailed"
                        : "hostKey.probeFailed",
                );
        }
    }

    const challenge = "challenge" in state ? state.challenge : undefined;
    const busy = state.status === "probing" || state.status === "confirming";
    const errorMessage = rejected
        ? t("localApiSession.description")
        : state.status === "failed"
            ? failureMessage(state.failure)
            : undefined;

    return (
        <div className="space-y-2">
            <div className="flex gap-2">
                <button
                    type="button"
                    disabled={busy || rejected || Boolean(challenge)}
                    onClick={() => void beginProbe()}
                    className="flex-1 rounded-md border border-border px-3 py-2 text-sm hover:bg-accent disabled:opacity-50"
                >
                    {t(
                        state.status === "probing"
                            ? "hostKey.checking"
                            : "hostKey.check",
                    )}
                </button>

                {state.status === "probing" && (
                    <button
                        type="button"
                        onClick={cancelProbe}
                        className="rounded-md px-3 py-2 text-sm hover:bg-accent"
                    >
                        {t("hostForm.cancel")}
                    </button>
                )}
            </div>

            {state.status === "trusted" && (
                <p role="status" className="text-xs text-muted-foreground">
                    {t("hostKey.trusted")}
                </p>
            )}

            {!challenge && errorMessage && (
                <p role="alert" className="text-xs text-destructive">
                    {errorMessage}
                </p>
            )}

            {challenge && (
                <HostKeyConfirmationDialog
                    key={challenge.confirmationId}
                    challenge={challenge}
                    pending={state.status === "confirming"}
                    disabled={rejected || state.status === "failed"}
                    errorMessage={errorMessage}
                    onConfirm={(value) => void saveTrust(value)}
                    onClose={closeDialog}
                />
            )}
        </div>
    );
}
