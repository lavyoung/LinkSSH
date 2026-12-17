import {useId, useState, type FormEvent} from "react";
import {useTranslation} from "react-i18next";
import type {HostConfigurationRequest} from "./host.api";

/** 表单基础校验失败的原因，对应国际化资源键。 */
type ValidationError =
    | "required"
    | "port"
    | "credentialReference"
    | "fingerprint";

/** 新增与编辑共用的表单输入及回调。 */
interface HostConfigurationFormProps {
    /** 编辑时的完整配置；新增时不传。 */
    initialValue?: HostConfigurationRequest;

    /** 外层保存操作是否正在进行。 */
    pending: boolean;

    /** 外层提供的安全、本地化保存失败提示。 */
    errorMessage?: string;

    /** 接收通过基础校验的完整配置，由外层执行保存。 */
    onSubmit: (configuration: HostConfigurationRequest) => void;

    /** 通知外层关闭表单。 */
    onCancel: () => void;
}

/** 固定字段定义，避免重复维护六套标签与输入结构。 */
const FIELDS = [
    {name: "displayName", type: "text"},
    {name: "hostname", type: "text"},
    {name: "port", type: "number"},
    {name: "username", type: "text"},
    {name: "credentialReference", type: "text"},
    {name: "expectedHostKeyFingerprint", type: "text"},
] as const;

/** 凭据标识使用标准的 UUID 文本格式。 */
const UUID_PATTERN =
    /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** 与后端请求契约一致的 SHA-256 主机指纹格式。 */
const FINGERPRINT_PATTERN = /^SHA256:[A-Za-z0-9+/]{43}$/;

/**
 * 编辑主机配置并提交完整请求数据。
 *
 * 不读取凭据正文、不建立 SSH 会话，也不直接访问后端或全局 Store。
 *
 * @param props 初始配置、保存状态、错误提示与提交/取消回调
 * @returns 新增与编辑共用的主机配置表单
 */
export function HostConfigurationForm({
                                          initialValue,
                                          pending,
                                          errorMessage,
                                          onSubmit,
                                          onCancel,
                                      }: HostConfigurationFormProps) {
    const {t} = useTranslation();
    const formId = useId();
    const [validationError, setValidationError] =
        useState<ValidationError>();

    const message = validationError
        ? t(`hostForm.validation.${validationError}`)
        : errorMessage;

    /**
     * 将输入转换为完整配置，通过基础校验后交给外层保存。
     *
     * @param event 当前表单的提交事件
     */
    function handleSubmit(event: FormEvent<HTMLFormElement>): void {
        event.preventDefault();

        if (pending) {
            return;
        }

        const data = new FormData(event.currentTarget);
        const read = (name: string) =>
            String(data.get(name) ?? "").trim();

        const displayName = read("displayName");
        const hostname = read("hostname");
        const portText = read("port");
        const username = read("username");
        const credentialReference = read("credentialReference");
        const expectedHostKeyFingerprint = read(
            "expectedHostKeyFingerprint",
        );

        if (
            !displayName ||
            !hostname ||
            !portText ||
            !username ||
            !credentialReference ||
            !expectedHostKeyFingerprint
        ) {
            setValidationError("required");
            return;
        }

        const port = Number(portText);

        if (!Number.isInteger(port) || port < 1 || port > 65535) {
            setValidationError("port");
            return;
        }

        if (!UUID_PATTERN.test(credentialReference)) {
            setValidationError("credentialReference");
            return;
        }

        if (!FINGERPRINT_PATTERN.test(expectedHostKeyFingerprint)) {
            setValidationError("fingerprint");
            return;
        }

        setValidationError(undefined);

        onSubmit({
            displayName,
            hostname,
            port,
            username,
            credentialReference,
            expectedHostKeyFingerprint,
        });
    }

    return (
        <form
            noValidate
            autoComplete="off"
            aria-busy={pending}
            onSubmit={handleSubmit}
            onChange={() => setValidationError(undefined)}
            className="space-y-4"
        >
            <fieldset disabled={pending} className="space-y-4">
                {FIELDS.map((field) => {
                    const inputId = `${formId}-${field.name}`;
                    const defaultValue =
                        initialValue?.[field.name] ??
                        (field.name === "port" ? 22 : "");

                    return (
                        <div key={field.name} className="space-y-1.5">
                            <label
                                htmlFor={inputId}
                                className="block text-sm font-medium"
                            >
                                {t(`hostForm.${field.name}`)}
                            </label>

                            <input
                                id={inputId}
                                name={field.name}
                                type={field.type}
                                required
                                defaultValue={defaultValue}
                                min={field.name === "port" ? 1 : undefined}
                                max={field.name === "port" ? 65535 : undefined}
                                step={field.name === "port" ? 1 : undefined}
                                spellCheck={false}
                                className="h-10 w-full rounded-md border border-input bg-background px-3 text-sm outline-none focus-visible:ring-2 focus-visible:ring-ring/40 disabled:opacity-60"
                            />
                        </div>
                    );
                })}
            </fieldset>

            <p className="text-xs leading-5 text-muted-foreground">
                {t("hostForm.securityNotice")}
            </p>

            {message && (
                <p role="alert" className="text-sm text-destructive">
                    {message}
                </p>
            )}

            <div className="flex justify-end gap-2">
                <button
                    type="button"
                    disabled={pending}
                    onClick={onCancel}
                    className="h-9 rounded-md border border-input px-4 text-sm hover:bg-accent disabled:opacity-50"
                >
                    {t("hostForm.cancel")}
                </button>

                <button
                    type="submit"
                    disabled={pending}
                    className="h-9 rounded-md bg-primary px-4 text-sm text-primary-foreground hover:opacity-90 disabled:opacity-50"
                >
                    {t(pending ? "hostForm.saving" : "hostForm.save")}
                </button>
            </div>
        </form>
    );
}
