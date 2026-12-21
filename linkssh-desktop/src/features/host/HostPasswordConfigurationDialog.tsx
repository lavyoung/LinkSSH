import {useEffect, useId, useRef, useState} from "react";
import {useTranslation} from "react-i18next";
import {ApiError} from "../../app/api/request";
import {useLocalApiSessionStore} from "../../app/api/local-api-session.store";
import {getHost} from "./host.api";
import {configureHostPassword, type CredentialTarget} from "./credential.api";
import {HostPasswordDialog} from "./HostPasswordDialog";

/** 只保存目标及稳定错误码，不持有密码。 */
type ConfigurationState =
    | { status: "loading" | "configured" }
    | { status: "ready"; target: CredentialTarget }
    | { status: "error"; code?: string };

interface HostPasswordConfigurationDialogProps {
    /** 本次操作固定的主机标识，父层按该标识设置 key。 */
    hostId: string;

    /** 保存成功后关闭弹窗并刷新列表，不重放保存。 */
    onSaved: (hostId: string) => void;

    /** 关闭并卸载当前组件。 */
    onClose: () => void;
}

/**
 * 加载最新主机详情，并编排一次显式密码保存。
 *
 * 不读取已存密码，不把密码写入组件状态。
 * 保存失败后须关闭并重新核对主机状态。
 *
 * @param props 固定主机及保存、关闭通知
 * @returns 加载提示或密码录入弹窗
 */
export function HostPasswordConfigurationDialog({
                                                    hostId,
                                                    onSaved,
                                                    onClose,
                                                }: HostPasswordConfigurationDialogProps) {
    const {t} = useTranslation();
    const rejected = useLocalApiSessionStore((value) => value.rejected);
    const titleId = useId();
    const shellRef = useRef<HTMLDialogElement>(null);
    const mounted = useRef(false);

    const operation = useRef<"idle" | "saving" | "finished">("idle");
    const [configuration, setConfiguration] =
        useState<ConfigurationState>({status: "loading"});
    const [pending, setPending] = useState(false);
    const [failure, setFailure] = useState<{ code?: string }>();

    const showShell = configuration.status !== "ready";

    useEffect(() => {
        mounted.current = true;
        const controller = new AbortController();

        if (!useLocalApiSessionStore.getState().rejected) {
            void getHost(hostId, controller.signal)
                .then((host) => {
                    if (controller.signal.aborted) {
                        return;
                    }

                    if (host.hostId !== hostId) {
                        setConfiguration({status: "error"});
                    } else if (host.credentialConfigured) {
                        setConfiguration({status: "configured"});
                    } else {
                        setConfiguration({
                            status: "ready",
                            target: {
                                hostId: host.hostId,
                                hostname: host.hostname,
                                port: host.port,
                                username: host.username,
                            },
                        });
                    }
                })
                .catch((error: unknown) => {
                    if (!controller.signal.aborted) {
                        setConfiguration({
                            status: "error",
                            code: error instanceof ApiError
                                ? error.code
                                : undefined,
                        });
                    }
                });
        }

        return () => {
            mounted.current = false;
            controller.abort();
        };
    }, [hostId]);

    useEffect(() => {
        if (!showShell) {
            return;
        }

        const dialog = shellRef.current;
        if (dialog && !dialog.open) {
            dialog.showModal();
        }

        return () => {
            if (dialog?.open) {
                dialog.close();
            }
        };
    }, [showShell]);

    /** 保存期间不将关闭解释为撤销服务端写入。 */
    function requestClose(): void {
        if (operation.current !== "saving") {
            onClose();
        }
    }

    /**
     * 当前快照只提交一次，失败后先关闭并重新加载。
     *
     * @param target 弹窗展示的固定目标快照
     * @param password 本次提交的短期密码字符串
     */
    async function save(
        target: CredentialTarget,
        password: string,
    ): Promise<void> {
        if (
            !mounted.current ||
            operation.current !== "idle" ||
            useLocalApiSessionStore.getState().rejected ||
            configuration.status !== "ready" ||
            target !== configuration.target
        ) {
            password = "";
            return;
        }

        operation.current = "saving";
        setPending(true);
        let saved = false;

        try {
            const submission = configureHostPassword(target, password);
            password = "";
            await submission;
            saved = true;
        } catch (error: unknown) {
            if (mounted.current) {
                setFailure({
                    code: error instanceof ApiError ? error.code : undefined,
                });
            }
        } finally {
            password = "";
            operation.current = "finished";
            if (mounted.current) {
                setPending(false);
            }
        }

        if (saved && mounted.current) {
            onSaved(hostId);
        }
    }

    let saveMessage: string | undefined;

    if (rejected) {
        saveMessage = t("localApiSession.description");
    } else if (failure) {
        switch (failure.code) {
            case "HOST.NOT_FOUND":
                saveMessage = t("hostEditor.notFound");
                break;
            case "EXECUTION.CREDENTIAL_ENDPOINT_CHANGED":
                saveMessage = t("credential.endpointChanged");
                break;
            case "EXECUTION.CREDENTIAL_ALREADY_CONFIGURED":
                saveMessage = t("credential.alreadyConfigured");
                break;
            case "REQUEST.INVALID":
            case "REQUEST.BODY_INVALID":
            case "REQUEST.BODY_TOO_LARGE":
                saveMessage = t("credential.invalid");
                break;
            default:
                saveMessage = t("credential.saveFailed");
        }
    }

    if (configuration.status === "ready") {
        return (
            <HostPasswordDialog
                target={configuration.target}
                pending={pending}
                disabled={rejected || Boolean(failure)}
                errorMessage={saveMessage}
                onSubmit={(target, password) => void save(target, password)}
                onClose={requestClose}
            />
        );
    }

    const message = rejected
        ? t("localApiSession.description")
        : configuration.status === "configured"
            ? t("credential.alreadyConfigured")
            : configuration.status === "error"
                ? t(
                    configuration.code === "HOST.NOT_FOUND"
                        ? "hostEditor.notFound"
                        : "credential.loadFailed",
                )
                : t("credential.loading");

    return (
        <dialog
            ref={shellRef}
            aria-labelledby={titleId}
            onCancel={(event) => {
                event.preventDefault();
                requestClose();
            }}
            className="m-auto w-[min(560px,calc(100vw-32px))] rounded-xl border border-border bg-background p-5 text-foreground shadow-2xl backdrop:bg-black/60"
        >
            <h2 id={titleId} className="text-base font-semibold">
                {t("credential.title")}
            </h2>

            <p
                role={configuration.status === "error" || rejected
                    ? "alert"
                    : "status"}
                className="my-4 text-sm text-muted-foreground"
            >
                {message}
            </p>

            <div className="flex justify-end">
                <button
                    type="button"
                    autoFocus
                    onClick={requestClose}
                    className="rounded-md border border-border px-4 py-2 text-sm hover:bg-accent"
                >
                    {t("common.close")}
                </button>
            </div>
        </dialog>
    );
}
