import {useEffect, useId, useRef, useState} from "react";
import {useTranslation} from "react-i18next";
import {ApiError} from "../../app/api/request";
import {useLocalApiSessionStore} from "../../app/api/local-api-session.store";
import {createHost, getHost, type HostConfigurationRequest, updateHost,} from "./host.api";
import {HostConfigurationForm} from "./HostConfigurationForm";

/** 新增不需要已有标识，编辑必须指定目标主机。 */
export type HostEditorTarget =
    | { mode: "create" }
    | { mode: "edit"; hostId: string };

/** 编辑前加载完整配置的状态。 */
type ConfigurationState =
    | { status: "loading" }
    | { status: "ready"; configuration?: HostConfigurationRequest }
    | { status: "error"; notFound: boolean };

/** 保存失败仅保留可用于安全提示的信息。 */
type SaveFailure =
    | { kind: "unknown" }
    | { kind: "http"; status: number };

/** 弹窗所需的编辑目标与完成通知。 */
interface HostConfigurationDialogProps {
    /** 当前新增或编辑的目标，弹窗打开期间保持不变。 */
    target: HostEditorTarget;

    /** 保存成功后通知外层刷新列表。 */
    onSaved: (hostId: string) => void;

    /** 关闭并卸载当前弹窗。 */
    onClose: () => void;
}

/**
 * 编排主机配置加载与保存。
 *
 * 弹窗挂载时打开，关闭时由外层卸载。
 * 编辑始终读取完整详情，不从侧栏展示对象拼装配置。
 *
 * @param props 编辑目标和保存、关闭回调
 * @returns 主机配置模态弹窗
 */
export function HostConfigurationDialog({
                                            target,
                                            onSaved,
                                            onClose,
                                        }: HostConfigurationDialogProps) {
    const {t} = useTranslation();
    const rejected = useLocalApiSessionStore((state) => state.rejected);
    const titleId = useId();
    const dialogRef = useRef<HTMLDialogElement>(null);
    const submittingRef = useRef(false);

    const hostId = target.mode === "edit" ? target.hostId : undefined;

    const [configurationState, setConfigurationState] =
        useState<ConfigurationState>(() =>
            hostId
                ? {status: "loading"}
                : {status: "ready"},
        );
    const [pending, setPending] = useState(false);
    const [saveFailure, setSaveFailure] = useState<SaveFailure>();

    useEffect(() => {
        const dialog = dialogRef.current;

        if (dialog && !dialog.open) {
            dialog.showModal();
        }

        return () => {
            if (dialog?.open) {
                dialog.close();
            }
        };
    }, []);

    useEffect(() => {
        if (!hostId) {
            return;
        }

        const controller = new AbortController();

        void getHost(hostId, controller.signal)
            .then((configuration) => {
                if (!controller.signal.aborted) {
                    setConfigurationState({
                        status: "ready",
                        configuration,
                    });
                }
            })
            .catch((error: unknown) => {
                if (!controller.signal.aborted) {
                    setConfigurationState({
                        status: "error",
                        notFound:
                            error instanceof ApiError &&
                            error.status === 404,
                    });
                }
            });

        return () => controller.abort();
    }, [hostId]);

    /**
     * 保存期间阻止关闭，避免把关闭界面误认为取消了写入。
     */
    function requestClose(): void {
        if (!submittingRef.current) {
            onClose();
        }
    }

    /**
     * 保存完整配置，失败时保留表单输入。
     *
     * @param configuration 通过表单基础校验的完整配置
     */
    async function save(
        configuration: HostConfigurationRequest,
    ): Promise<void> {
        if (submittingRef.current || useLocalApiSessionStore.getState().rejected) {
            return;
        }

        submittingRef.current = true;
        setPending(true);
        setSaveFailure(undefined);

        let savedHostId: string;

        try {
            if (target.mode === "edit") {
                await updateHost(target.hostId, configuration);
                savedHostId = target.hostId;
            } else {
                const result = await createHost(configuration);
                savedHostId = result.hostId;
            }
        } catch (error) {
            setSaveFailure(
                error instanceof ApiError
                    ? {kind: "http", status: error.status}
                    : {kind: "unknown"},
            );
            return;
        } finally {
            submittingRef.current = false;
            setPending(false);
        }

        onSaved(savedHostId);
    }

    let errorMessage: string | undefined;

    if (rejected) {
        errorMessage = t("localApiSession.description");
    } else if (saveFailure?.kind === "unknown") {
        errorMessage = t("hostEditor.saveFailed");
    } else if (saveFailure?.kind === "http") {
        switch (saveFailure.status) {
            case 400:
                errorMessage = t("hostEditor.invalid");
                break;
            case 404:
                errorMessage = t("hostEditor.notFound");
                break;
            default:
                errorMessage = t("hostEditor.httpFailed", {
                    status: saveFailure.status,
                });
        }
    }

    return (
        <dialog
            ref={dialogRef}
            aria-labelledby={titleId}
            onCancel={(event) => {
                event.preventDefault();
                requestClose();
            }}
            className="m-auto max-h-[calc(100vh-48px)] w-[min(560px,calc(100vw-32px))] overflow-y-auto rounded-xl border border-border bg-background p-0 text-foreground shadow-2xl backdrop:bg-black/60"
        >
            <header className="flex items-center justify-between border-b border-border px-5 py-3">
                <h2 id={titleId} className="text-base font-semibold">
                    {t(
                        target.mode === "create"
                            ? "hostEditor.create"
                            : "hostEditor.edit",
                    )}
                </h2>

                <button
                    type="button"
                    disabled={pending}
                    onClick={requestClose}
                    className="rounded-md px-3 py-1 text-sm hover:bg-accent disabled:opacity-50"
                >
                    {t("common.close")}
                </button>
            </header>

            <div className="p-5">
                {rejected && configurationState.status !== "ready" && (
                    <p role="alert" className="mb-3 text-sm text-destructive">
                        {t("localApiSession.description")}
                    </p>
                )}
                {!rejected && configurationState.status === "loading" && (
                    <p role="status" className="text-sm text-muted-foreground">
                        {t("hostEditor.loading")}
                    </p>
                )}

                {!rejected && configurationState.status === "error" && (
                    <p role="alert" className="text-sm text-destructive">
                        {t(
                            configurationState.notFound
                                ? "hostEditor.notFound"
                                : "hostEditor.loadFailed",
                        )}
                    </p>
                )}

                {configurationState.status === "ready" && (
                    <HostConfigurationForm
                        initialValue={configurationState.configuration}
                        pending={pending}
                        disabled={rejected}
                        errorMessage={errorMessage}
                        onSubmit={(configuration) => {
                            void save(configuration);
                        }}
                        onCancel={requestClose}
                    />
                )}
            </div>
        </dialog>
    );
}
