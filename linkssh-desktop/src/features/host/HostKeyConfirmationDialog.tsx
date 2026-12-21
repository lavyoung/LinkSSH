import {useEffect, useId, useRef} from "react";
import {useTranslation} from "react-i18next";
import type {HostKeyChallengeResponse} from "./host-key.api";

/** 展示及用户操作参数，异步确认和关闭状态由父组件编排。 */
interface HostKeyConfirmationDialogProps {
    /** 当前探测结果；新结果应以 confirmationId 为 key 重新挂载。 */
    challenge: Readonly<HostKeyChallengeResponse>;

    /** 正在保存信任时，禁止重复确认和关闭。 */
    pending: boolean;

    /** 如本地会话失效，只禁止确认，仍允许关闭。 */
    disabled?: boolean;

    /** 父组件按稳定错误码生成的本地化提示。 */
    errorMessage?: string;

    /** 明确确认当前结果；父组件负责提交去重和异步结果。 */
    onConfirm: (challenge: Readonly<HostKeyChallengeResponse>) => void;

    /** 请求关闭，父组件收到通知后卸载弹窗。 */
    onClose: () => void;
}

/**
 * 展示首次连接前需要核对的服务器身份。
 *
 * 不自动探测或提交确认，不展示内部确认标识，也不采集密码。
 * 有效期只用于展示，最终是否有效由服务端判断。
 *
 * @param props 探测结果、受控提交状态和操作回调
 * @returns 服务器身份确认模态弹窗
 */
export function HostKeyConfirmationDialog({
                                              challenge,
                                              pending,
                                              disabled = false,
                                              errorMessage,
                                              onConfirm,
                                              onClose,
                                          }: HostKeyConfirmationDialogProps) {
    const {t, i18n} = useTranslation();
    const titleId = useId();
    const descriptionId = useId();
    const dialogRef = useRef<HTMLDialogElement>(null);

    const expiresAt = new Date(challenge.expiresAt);
    const validExpiry = !Number.isNaN(expiresAt.getTime());
    const expiryText = validExpiry
        ? new Intl.DateTimeFormat(i18n.resolvedLanguage ?? "zh-CN", {
            year: "numeric",
            month: "2-digit",
            day: "2-digit",
            hour: "2-digit",
            minute: "2-digit",
            second: "2-digit",
        }).format(expiresAt)
        : t("hostKey.invalidExpiry");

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

    function requestClose(): void {
        if (!pending) {
            onClose();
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
                    {t("hostKey.title")}
                </h2>
            </header>

            <div className="space-y-4 p-5">
                <p id={descriptionId} className="text-sm text-muted-foreground">
                    {t("hostKey.description")}
                </p>

                <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-3 text-sm">
                    <dt className="text-muted-foreground">
                        {t("hostForm.hostname")}
                    </dt>
                    <dd className="break-all font-mono">{challenge.hostname}</dd>

                    <dt className="text-muted-foreground">
                        {t("hostForm.port")}
                    </dt>
                    <dd className="font-mono">{challenge.port}</dd>

                    <dt className="text-muted-foreground">
                        {t("hostForm.username")}
                    </dt>
                    <dd className="break-all font-mono">{challenge.username}</dd>

                    <dt className="text-muted-foreground">
                        {t("hostKey.algorithm")}
                    </dt>
                    <dd className="break-all font-mono">
                        {challenge.keyAlgorithm}
                    </dd>

                    <dt className="text-muted-foreground">
                        {t("hostKey.fingerprint")}
                    </dt>
                    <dd className="select-all break-all font-mono">
                        {challenge.fingerprint}
                    </dd>

                    <dt className="text-muted-foreground">
                        {t("hostKey.expiresAt")}
                    </dt>
                    <dd>
                        <time dateTime={validExpiry ? challenge.expiresAt : undefined}>
                            {expiryText}
                        </time>
                    </dd>
                </dl>

                <p className="rounded-md border border-border bg-muted px-3 py-2 text-sm text-muted-foreground">
                    {t("hostKey.notice")}
                </p>

                {errorMessage && (
                    <p role="alert" className="text-sm text-destructive">
                        {errorMessage}
                    </p>
                )}
            </div>

            <footer className="flex justify-end gap-2 border-t border-border px-5 py-3">
                <button
                    type="button"
                    autoFocus
                    disabled={pending}
                    onClick={requestClose}
                    className="rounded-md border border-border px-4 py-2 text-sm hover:bg-accent disabled:cursor-not-allowed disabled:opacity-50"
                >
                    {t("common.close")}
                </button>

                <button
                    type="button"
                    disabled={pending || disabled}
                    onClick={() => {
                        if (!pending && !disabled) {
                            onConfirm(challenge);
                        }
                    }}
                    className="rounded-md bg-primary px-4 py-2 text-sm text-primary-foreground hover:bg-primary/90 disabled:cursor-not-allowed disabled:opacity-50"
                >
                    {t(pending ? "hostKey.confirming" : "hostKey.confirm")}
                </button>
            </footer>
        </dialog>
    );
}
