import {create} from "zustand";

/**
 * 当前应用启动周期内观察到的本地会话状态。
 *
 * 只保存非敏感状态，不持久化。
 */
interface LocalApiSessionState {
    /**
     * 是否已经收到明确的本地认证拒绝。
     *
     * false 只表示尚未观察到拒绝，不代表认证已成功。
     */
    rejected: boolean;

    /** 标记会话不可继续使用，重复调用不改变结果。 */
    reject: () => void;
}

/**
 * 为请求层和 React 页面提供同一份本地会话状态。
 *
 * 不提供重置入口；应用重新启动后重新初始化。
 */
export const useLocalApiSessionStore = create<LocalApiSessionState>()(
    (set, get) => ({
        rejected: false,

        reject: () => {
            if (!get().rejected) {
                set({rejected: true});
            }
        },
    }),
);

/**
 * 表示请求因已知的本地会话失效而在客户端被阻止。
 *
 * 与后端实际返回的 ApiError 区分，不伪造 HTTP 响应。
 */
export class LocalApiSessionRejectedError extends Error {
    constructor() {
        super("Local API session is unavailable; restart the application");
        this.name = "LocalApiSessionRejectedError";
    }
}

/**
 * 检查当前应用是否已确认本地会话不可使用。
 *
 * @throws LocalApiSessionRejectedError 当会话已被拒绝时抛出
 */
export function assertLocalApiSessionUsable(): void {
    if (useLocalApiSessionStore.getState().rejected) {
        throw new LocalApiSessionRejectedError();
    }
}
