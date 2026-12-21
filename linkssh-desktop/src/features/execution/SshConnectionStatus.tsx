import {useTranslation} from "react-i18next";
import {type SshConnectionState, useSshConnectionState,} from "./ssh-connection-state";

/** 各处统一使用的状态颜色，文案同时表达状态，避免只靠颜色区分。 */
const STATUS_COLORS: Record<SshConnectionState, string> = {
    CONNECTING: "bg-amber-500",
    CONNECTED: "bg-emerald-500",
    DISCONNECTING: "bg-amber-500",
    DISCONNECTED: "bg-muted-foreground/40",
    FAILED: "bg-destructive",
    UNKNOWN: "bg-amber-500",
};

interface SshConnectionStatusProps {
    /** 只读取此主机的运行记录，不使用配置中的假在线字段。 */
    hostId: string;

    /** 紧凑模式仅视觉隐藏文案，保留辅助技术可读内容。 */
    compact?: boolean;
}

/**
 * 侧栏、顶部栏和终端共用的会话状态显示。
 *
 * @param props 主机标识及显示密度
 * @returns 状态色点和本地化说明
 */
export function SshConnectionStatus({
                                        hostId,
                                        compact = false,
                                    }: SshConnectionStatusProps) {
    const {t} = useTranslation();
    const state = useSshConnectionState(hostId);
    const label = t(`sshSession.status.${state}`);

    return (
        <span
            title={label}
            className="inline-flex shrink-0 items-center gap-2 text-xs text-muted-foreground"
        >
            <span
                aria-hidden="true"
                className={`size-2 shrink-0 rounded-full ${STATUS_COLORS[state]}`}
            />
            <span className={compact ? "sr-only" : undefined}>
                {label}
            </span>
        </span>
    );
}
