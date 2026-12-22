import {useTranslation} from "react-i18next";
import {useLocalApiSessionStore} from "../../app/api/local-api-session.store";
import {SshConnectionStatus} from "./SshConnectionStatus";
import {useSshSessionOperations} from "./ssh-session.operations";
import {useHostSshSession} from "./ssh-session.store";

interface SshSessionControlsProps {
    /** 操作目标只使用配置 UUID，不接收密码、指纹或服务地址。 */
    hostId: string;

    /** 配置加载等父级流程需要暂时阻止操作。 */
    disabled?: boolean;
}

/**
 * 将已识别的稳定错误码映射到资源键，未知码使用统一兜底。
 *
 * @param code 已经过请求层格式校验的公共错误码
 * @returns 本地资源键，不展示原始响应或异常信息
 */
function failureMessageKey(code: string | undefined) {
    switch (code) {
        case "EXECUTION.CONFIGURATION_REQUIRED":
            return "sshSession.errors.configurationRequired" as const;
        case "EXECUTION.CREDENTIAL_UNAVAILABLE":
            return "sshSession.errors.credentialUnavailable" as const;
        case "EXECUTION.HOST_KEY_MISMATCH":
            return "sshSession.errors.hostKeyMismatch" as const;
        case "EXECUTION.AUTHENTICATION_FAILED":
            return "sshSession.errors.authenticationFailed" as const;
        case "EXECUTION.SESSION_BUSY":
            return "sshSession.errors.sessionBusy" as const;
        case "HOST.NOT_FOUND":
            return "sshSession.errors.hostNotFound" as const;
        default:
            return "sshSession.errors.failed" as const;
    }
}

/**
 * 提供用户主动触发的连接、状态查询和断开入口。
 *
 * 网络与防重入统一由操作 Store 处理；
 * 组件卸载不取消已提交的写操作。
 *
 * @param props 主机标识和父级禁用状态
 * @returns 操作区及安全失败提示
 */
export function SshSessionControls({
                                       hostId,
                                       disabled = false,
                                   }: SshSessionControlsProps) {
    const {t} = useTranslation();
    const tracked = useHostSshSession(hostId);
    const operation = useSshSessionOperations(
        (state) => state.operationsByHost[hostId],
    );
    const connect = useSshSessionOperations((state) => state.connect);
    const refresh = useSshSessionOperations((state) => state.refresh);
    const disconnect = useSshSessionOperations((state) => state.disconnect);
    const rejected = useLocalApiSessionStore((state) => state.rejected);

    const blocked = disabled || rejected || operation?.pending === true;

    const unknownConnection =
        !tracked &&
        operation?.kind === "connect" &&
        operation.failure?.outcomeUnknown === true;

    const buttonClass =
        "rounded-md border border-border px-2 py-2 text-xs hover:bg-accent disabled:cursor-not-allowed disabled:opacity-50";

    let failureMessage: string | undefined;

    if (!rejected && operation?.failure) {
        if (unknownConnection) {
            failureMessage = t("sshSession.errors.unknownConnection");
        } else if (operation.failure.outcomeUnknown) {
            failureMessage = t("sshSession.errors.unknownDisconnection");
        } else if (operation.kind === "refresh") {
            failureMessage = t("sshSession.errors.refreshFailed");
        } else {
            failureMessage = t(failureMessageKey(operation.failure.code));
        }
    }

    return (
        <section
            aria-label={t("sshSession.title")}
            aria-busy={operation?.pending === true}
            className="space-y-2"
        >
            <SshConnectionStatus hostId={hostId}/>

            <div className="grid grid-cols-3 gap-2">
                <button
                    type="button"
                    disabled={blocked || Boolean(tracked) || unknownConnection}
                    onClick={() => void connect(hostId)}
                    className={buttonClass}
                >
                    {t(
                        operation?.pending && operation.kind === "connect"
                            ? "sshSession.connecting"
                            : "sshSession.connect",
                    )}
                </button>

                <button
                    type="button"
                    disabled={blocked || !tracked}
                    onClick={() => void refresh(hostId)}
                    className={buttonClass}
                >
                    {t(
                        operation?.pending && operation.kind === "refresh"
                            ? "sshSession.refreshing"
                            : "sshSession.refresh",
                    )}
                </button>

                <button
                    type="button"
                    disabled={blocked || !tracked}
                    onClick={() => void disconnect(hostId)}
                    className={buttonClass}
                >
                    {t(
                        operation?.pending && operation.kind === "disconnect"
                            ? "sshSession.disconnecting"
                            : "sshSession.disconnect",
                    )}
                </button>
            </div>

            <p className="text-xs text-muted-foreground">
                {t("sshSession.observationNotice")}
            </p>

            {failureMessage && (
                <p role="alert" className="text-xs text-destructive">
                    {failureMessage}
                </p>
            )}
        </section>
    );
}
