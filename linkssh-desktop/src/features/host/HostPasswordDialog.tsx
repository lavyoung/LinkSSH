import {type FormEvent, useEffect, useId, useRef} from "react";
import {useTranslation} from "react-i18next";
import type {CredentialTarget} from "./credential.api";

interface HostPasswordDialogProps {
    /** 录入前从详情接口取得的固定快照，变化时由父层重新挂载。 */
    target: CredentialTarget;

    /** 正在保存时，禁止再次提交和关闭。 */
    pending: boolean;

    /** 会话失效等情况下禁止提交，但仍允许关闭。 */
    disabled?: boolean;

    /** 父层按稳定错误码生成的安全本地化提示。 */
    errorMessage?: string;

    /** 父层负责同步防重入和异步保存，不持久化此密码。 */
    onSubmit: (target: CredentialTarget, password: string) => void;

    /** 父层收到通知后卸载弹窗。 */
    onClose: () => void;
}

/**
 * 录入一次需要明确保存的 SSH 密码。
 *
 * 密码仅位于输入控件及提交所需的短期变量，
 * 不进入 React 状态或全局 Store。
 * 不读取已存密码，不修改空白，不保证 JS 字符串可物理清零。
 *
 * @param props 固定目标、保存状态与操作回调
 * @returns 密码保存模态弹窗
 */
export function HostPasswordDialog({
                                       target,
                                       pending,
                                       disabled = false,
                                       errorMessage,
                                       onSubmit,
                                       onClose,
                                   }: HostPasswordDialogProps) {
    const {t} = useTranslation();
    const titleId = useId();
    const descriptionId = useId();
    const passwordId = useId();
    const dialogRef = useRef<HTMLDialogElement>(null);
    const passwordRef = useRef<HTMLInputElement>(null);

    useEffect(() => {
        const dialog = dialogRef.current;
        const input = passwordRef.current;

        if (dialog && !dialog.open) {
            dialog.showModal();
        }

        return () => {
            if (input) {
                input.value = "";
            }
            if (dialog?.open) {
                dialog.close();
            }
        };
    }, []);

    useEffect(() => {
        if (disabled && passwordRef.current) {
            passwordRef.current.value = "";
        }
    }, [disabled]);

    /** 关闭前清空输入，保存期间不把关闭解释为撤销写入。 */
    function requestClose(): void {
        if (pending) {
            return;
        }
        if (passwordRef.current) {
            passwordRef.current.value = "";
        }
        onClose();
    }

    /**
     * 原样提交密码，立即清空控件，并在回调返回后释放本地引用。
     *
     * @param event 当前表单提交事件
     */
    function handleSubmit(event: FormEvent<HTMLFormElement>): void {
        event.preventDefault();

        const input = passwordRef.current;
        if (pending || disabled || !input) {
            return;
        }

        let password = input.value;
        input.value = "";

        try {
            onSubmit(target, password);
        } finally {
            password = "";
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
                    {t("credential.title")}
                </h2>
            </header>

            <form
                onSubmit={handleSubmit}
                autoComplete="off"
                className="space-y-4 p-5"
            >
                <p id={descriptionId} className="text-sm text-muted-foreground">
                    {t("credential.notice")}
                </p>

                <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-2 text-sm">
                    <dt className="text-muted-foreground">
                        {t("hostForm.hostname")}
                    </dt>
                    <dd className="break-all font-mono">{target.hostname}</dd>

                    <dt className="text-muted-foreground">
                        {t("hostForm.port")}
                    </dt>
                    <dd className="font-mono">{target.port}</dd>

                    <dt className="text-muted-foreground">
                        {t("hostForm.username")}
                    </dt>
                    <dd className="break-all font-mono">{target.username}</dd>
                </dl>

                <fieldset disabled={pending || disabled} className="space-y-2">
                    <label
                        htmlFor={passwordId}
                        className="block text-sm font-medium"
                    >
                        {t("credential.password")}
                    </label>

                    <input
                        ref={passwordRef}
                        id={passwordId}
                        type="password"
                        autoComplete="off"
                        autoCapitalize="none"
                        spellCheck={false}
                        defaultValue=""
                        className="h-10 w-full rounded-md border border-input bg-background px-3 text-sm outline-none focus-visible:ring-2 focus-visible:ring-ring/40 disabled:opacity-60"
                    />
                </fieldset>

                <p className="text-xs text-muted-foreground">
                    {t("credential.handling")}
                </p>

                {errorMessage && (
                    <p role="alert" className="text-sm text-destructive">
                        {errorMessage}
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
                        {t("common.close")}
                    </button>

                    <button
                        type="submit"
                        disabled={pending || disabled}
                        className="rounded-md bg-primary px-4 py-2 text-sm text-primary-foreground hover:bg-primary/90 disabled:opacity-50"
                    >
                        {t(pending ? "credential.saving" : "credential.save")}
                    </button>
                </footer>
            </form>
        </dialog>
    );
}
