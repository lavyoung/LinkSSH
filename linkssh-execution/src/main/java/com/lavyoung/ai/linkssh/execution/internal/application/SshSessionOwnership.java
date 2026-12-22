package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshSessionId;

import java.util.*;

/**
 * 记录本进程 SSH 连接的可信调用者归属，不保存认证凭证或 SSH 资源。
 *
 * <p>连接用例在网络连接前预留归属，连接失败或断开且资源回收后释放。
 * 有归属不代表已连接；终端用例仍须检查真实父连接状态，并由适配器协调
 * 打开通道与父连接关闭的竞争。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshSessionOwnership {

    /**
     * 正在连接和已连接的归属记录共用此容量。
     */
    private final int capacity;

    /**
     * 仅保存由可信应用用例登记的连接及调用者关联。
     */
    private final Map<SshSessionId, Ownership> owners = new HashMap<>();

    /**
     * 创建有界的连接归属表。
     *
     * @param capacity 同时保留的归属上限，范围为 1 至 1024
     * @throws IllegalArgumentException 当容量超出范围时抛出
     */
    SshSessionOwnership(int capacity) {
        if (capacity < 1 || capacity > 1024) {
            throw new IllegalArgumentException("SSH ownership capacity must be between 1 and 1024");
        }

        this.capacity = capacity;
    }

    /**
     * 为新连接原子预留调用者归属，不覆盖已有身份。
     *
     * @param callerSessionId 从可信认证入口取得的调用者会话身份
     * @param sessionId       后端为新连接生成的标识
     * @return 本次归属凭据；标识已占用或容量已满时为空
     * @throws NullPointerException 当任一参数为空时抛出
     */
    synchronized Optional<Ownership> reserve(UUID callerSessionId, SshSessionId sessionId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(sessionId, "SSH session id must not be null");

        if (owners.containsKey(sessionId) || owners.size() >= capacity) {
            return Optional.empty();
        }

        Ownership ownership = new Ownership(callerSessionId, sessionId);
        owners.put(sessionId, ownership);
        return Optional.of(ownership);
    }

    /**
     * 查找当前调用者的原归属凭据，缺失和归属不符统一返回空。
     *
     * @param callerSessionId 当前可信调用者身份
     * @param sessionId       待访问的 SSH 连接标识
     * @return 当前归属凭据，不保证随后网络连接仍存活
     * @throws NullPointerException 当任一参数为空时抛出
     */
    synchronized Optional<Ownership> find(UUID callerSessionId, SshSessionId sessionId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(sessionId, "SSH session id must not be null");

        Ownership ownership = owners.get(sessionId);
        return ownership != null && ownership.callerSessionId().equals(callerSessionId)
            ? Optional.of(ownership)
            : Optional.empty();
    }

    /**
     * 资源已清理后释放本次归属，旧对象不能清理新的连接归属。
     *
     * @param ownership reserve 或 find 返回的原对象
     * @return 是否实际释放；等值复制、迟到及重复释放返回 false
     * @throws NullPointerException 当归属凭据为空时抛出
     */
    synchronized boolean release(Ownership ownership) {
        Objects.requireNonNull(ownership, "SSH ownership must not be null");
        if (owners.get(ownership.sessionId()) != ownership) {
            return false;
        }

        owners.remove(ownership.sessionId());
        return true;
    }

    /**
     * 内部归属凭据，不作为 Token 或对外响应。
     *
     * @param callerSessionId 可信调用者身份
     * @param sessionId       对应 SSH 连接
     */
    record Ownership(UUID callerSessionId, SshSessionId sessionId) {
        /**
         * 校验完整归属信息。
         *
         * @throws NullPointerException 当任一参数为空时抛出
         */
        Ownership {
            Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
            Objects.requireNonNull(sessionId, "SSH session id must not be null");
        }

        /**
         * 避免普通对象日志泄露归属信息。
         *
         * @return 固定脱敏说明
         */
        @Override
        public String toString() {
            return "Ownership[redacted]";
        }

    }
}
