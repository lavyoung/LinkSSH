import {useEffect, useId, useRef, useState} from "react";
import {useTranslation} from "react-i18next";
import {ApiError} from "../../app/api/request";
import {useLocalApiSessionStore} from "../../app/api/local-api-session.store";
import {type SshSessionOperation, useSshSessionOperations,} from "../execution/ssh-session.operations";
import {type TrackedSshSession, useHostSshSession, useSshSessionStore,} from "../execution/ssh-session.store";
import {deleteHost} from "./host.api";
import type {HostItem} from "./host.types";

interface HostDeletionDialogProps {
    /** 打开弹窗时固定的配置快照，不随列表选择切换删除目标。 */
    host: Readonly<HostItem>;

    /** 关闭弹窗；提交过删除时要求父层重新加载列表核对。 */
    onClose: (refreshRequired: boolean) => void;
}

/**
 * 判断当前客户端是否仍有需要保留操作入口的会话工作。
 *
 * @param tracked 已知运行会话，包含待核对的记录
 * @param operation 正在进行或最近一次会话操作
 * @returns true 时先处理会话，不删除配置；不代表服务端全局互斥
 */
function sessionWorkRemains(
    tracked: TrackedSshSession | undefined,
    operation: SshSessionOperation | undefined,
): boolean {
    return Boolean(tracked) || operation?.pending === true || (
        operation?.kind === "connect" &&
        operation.failure?.outcomeUnknown === true
    );
}

/**
 * 确认并提交一次主机配置删除，不删除凭据、不隐式断开 SSH。
 *
 * 已提交的请求不因卸载而取消；
 * 失败后关闭并刷新，不在本弹窗重放。
 *
 * @param props 固定配置快照及带刷新语义的关闭通知
 * @returns 主机配置删除模态弹窗
 */
export function HostDeletionDialog({
                                       host,
                                       onClose,
                                   }: HostDeletionDialogProps) {
    const {t} = useTranslation();
    const titleId = useId();
    const descriptionId = useId();

    const dialogRef = useRef<HTMLDialogElement>(null);
    const mounted = useRef(false);
    const operation = useRef<"idle" | "deleting" | "finished">("idle");

    const [pending, setPending] = useState(false);
    const [failed, setFailed] = useState(false);

    const rejected = useLocalApiSessionStore((state) => state.rejected);
    const tracked = useHostSshSession(host.id);
    const sessionOperation = useSshSessionOperations(
        (state) => state.operationsByHost[host.id],
    );
    const sessionBlocked = sessionWorkRemains(tracked, sessionOperation);

    useEffect(() => {
        mounted.current = true;
        const dialog = dialogRef.current;

        if (dialog && !dialog.open) {
            dialog.showModal();
        }

        return () => {
            mounted.current = false;

            if (dialog?.open) {
                dialog.close();
            }
        };
    }, []);

    /** 提交中禁止关闭；请求结束后关闭必须重新核对列表。 */
    function requestClose(): void {
        if (operation.current !== "deleting") {
            onClose(operation.current === "finished");
        }
    }

    /** 提交前再次读取实时状态，防止忽略弹窗打开后的会话变化。 */
    async function confirmDeletion(): Promise<void> {
        if (
            !mounted.current ||
            operation.current !== "idle" ||
            useLocalApiSessionStore.getState().rejected ||
            sessionWorkRemains(
                useSshSessionStore.getState().sessionsByHost[host.id],
                useSshSessionOperations.getState().operationsByHost[host.id],
            )
        ) {
            return;
        }

        operation.current = "deleting";
        setPending(true);

        let removed = false;

        try {
            await deleteHost(host.id);
            removed = true;
        } catch (error: unknown) {
            if (
                error instanceof ApiError &&
                error.status === 404 &&
                error.code === "HOST.NOT_FOUND"
            ) {
                removed = true;
            } else if (mounted.current) {
                setFailed(true);
            }
        } finally {
            operation.current = "finished";

            if (mounted.current) {
                setPending(false);
            }
        }

        if (removed && mounted.current) {
            onClose(true);
        }
    }

    return (
        <dialog
            ref={dialogRef}
            aria-labelledby={titleId}
            aria-describedby={descriptionId}
            aria-busy={pending}
            onCancel={(event) => {
                event.preventDefault();
                requestClose();
            }}
            className="m-auto max-h-[calc(100vh-48px)] w-[min(560px,calc(100vw-32px))] overflow-y-auto rounded-xl border border-border bg-background p-0 text-foreground shadow-2xl backdrop:bg-black/60"
        >
            <header className="border-b border-border px-5 py-3">
                <h2 id={titleId} className="text-base font-semibold">
                    {t("hostDelete.title")}
                </h2>
            </header>

            <form
                onSubmit={(event) => {
                    event.preventDefault();
                    void confirmDeletion();
                }}
                className="space-y-4 p-5"
            >
                <p
                    id={descriptionId}
                    className="text-sm text-muted-foreground"
                >
                    {t("hostDelete.description")}
                </p>

                <p className="break-all font-semibold">{host.name}</p>

                <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-2 text-sm">
                    <dt className="text-muted-foreground">
                        {t("hostDelete.address")}
                    </dt>
                    <dd className="break-all font-mono">{host.address}</dd>

                    <dt className="text-muted-foreground">
                        {t("hostForm.username")}
                    </dt>
                    <dd className="break-all font-mono">{host.username}</dd>
                </dl>

                <p className="text-xs text-muted-foreground">
                    {t("hostDelete.retentionNotice")}
                </p>

                {sessionBlocked && (
                    <p role="status" className="text-sm text-muted-foreground">
                        {t("hostDelete.sessionBlocked")}
                    </p>
                )}

                {failed && !rejected && (
                    <p role="alert" className="text-sm text-destructive">
                        {t("hostDelete.failed")}
                    </p>
                )}

                <footer className="flex justify-end gap-2 border-t border-border pt-4">
                    <button
                        type="button"
                        autoFocus
                        disabled={pending}
                        onClick={requestClose}
                        className="rounded-md border border-border px-4 py-2 text-sm hover:bg-accent disabled:opacity-50"
                    >
                        {t(
                            failed
                                ? "hostDelete.closeAndRefresh"
                                : "common.close",
                        )}
                    </button>

                    <button
                        type="submit"
                        disabled={pending || failed || rejected || sessionBlocked}
                        className="rounded-md bg-destructive px-4 py-2 text-sm text-white hover:bg-destructive/90 disabled:opacity-50"
                    >
                        {t(
                            pending
                                ? "hostDelete.deleting"
                                : "hostDelete.confirm",
                        )}
                    </button>
                </footer>
            </form>
        </dialog>
    );
}
