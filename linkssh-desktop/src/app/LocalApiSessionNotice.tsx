import {CircleAlert} from "lucide-react";
import {useLocalApiSessionStore} from "./api/local-api-session.store";

/** 由应用外壳提供当前语言的提示文案。 */
interface LocalApiSessionNoticeProps {
    /** 提示标题。 */
    title: string;

    /** 失效原因与恢复方式说明。 */
    description: string;
}

/**
 * 展示当前应用启动周期内的本地会话失效提示。
 *
 * 不显示底层异常，不提供重试、状态重置或进程控制能力。
 *
 * @param props 当前语言的标题与说明
 * @returns 会话已被拒绝时返回提示，否则不渲染
 */
export function LocalApiSessionNotice({
                                          title,
                                          description,
                                      }: LocalApiSessionNoticeProps) {
    const rejected = useLocalApiSessionStore((state) => state.rejected);

    if (!rejected) {
        return null;
    }

    return (
        <section
            role="alert"
            aria-labelledby="local-api-session-notice-title"
            className="shrink-0 border-b border-border bg-card px-4 py-3 text-foreground"
        >
            <div className="flex items-start gap-3">
                <CircleAlert
                    aria-hidden="true"
                    className="mt-0.5 size-5 shrink-0"
                />

                <div className="min-w-0">
                    <h2
                        id="local-api-session-notice-title"
                        className="text-sm font-semibold"
                    >
                        {title}
                    </h2>
                    <p className="mt-1 text-sm text-muted-foreground">
                        {description}
                    </p>
                </div>
            </div>
        </section>
    );
}
