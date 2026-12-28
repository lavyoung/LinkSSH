package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Completion;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupObservation.Outcome;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * 有界保存清理提交的位置及尚未消费的任务结果。
 *
 * <p>提交前预留位置，接收后绑定唯一观察对象，完成观察后才移除。
 * 结果观察和诊断在锁外执行。本组件不提交任务、不取消任务，
 * 也不释放流注册表或 Execution 的资源额度。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalCleanupResults {

    /**
     * 待提交位置及未消费结果共同占用的容量。
     */
    private final int capacity;

    /**
     * 共享的最终失败诊断组件。
     */
    private final SshTerminalCleanupDiagnostics diagnostics;

    /**
     * 按打开操作登记，每个操作至多保留一份结果位置。
     */
    private final Map<UUID, Entry> registered = new HashMap<>();

    /**
     * 创建有界结果登记组件。
     *
     * @param capacity    装配时复用现有终端容量
     * @param diagnostics 共享的最终失败诊断组件
     * @throws IllegalArgumentException 容量不是正数
     * @throws NullPointerException     诊断组件为空
     */
    SshTerminalCleanupResults(
        int capacity, SshTerminalCleanupDiagnostics diagnostics) {

        if (capacity <= 0) {
            throw new IllegalArgumentException("Cleanup result capacity must be positive");
        }
        this.capacity = capacity;
        this.diagnostics = Objects.requireNonNull(
            diagnostics, "Cleanup diagnostics must not be null");
    }

    /**
     * 在提交清理任务前预留结果位置，避免接收任务后无处保存其句柄。
     *
     * @param reservation 原始流预留
     * @param reason      本次服务端关闭原因
     * @return 独占位置；该操作已有位置或容量已满时为空，本轮不提交新任务
     * @throws NullPointerException 任一参数为空
     */
    synchronized Optional<Entry> reserve(
        Reservation reservation, CloseReason reason) {

        Objects.requireNonNull(reservation, "Stream reservation must not be null");
        Objects.requireNonNull(reason, "Cleanup reason must not be null");
        UUID operationId = reservation.operationId();
        if (registered.containsKey(operationId) || registered.size() >= capacity) {
            return Optional.empty();
        }
        Entry entry = new Entry(reservation, reason);
        registered.put(operationId, entry);
        return Optional.of(entry);
    }

    /**
     * 为本次位置绑定已接收任务的结果句柄，只创建一个观察对象。
     *
     * @param entry      本次 reserve 返回的原始位置
     * @param completion 本次提交取得的结果句柄
     * @return 首次绑定成功时返回 true，旧位置或已经绑定时返回 false
     * @throws NullPointerException 任一参数为空
     */
    synchronized boolean attach(Entry entry, Completion completion) {
        Objects.requireNonNull(completion, "Cleanup completion must not be null");
        if (!isCurrent(entry) || entry.observation != null) {
            return false;
        }
        entry.observation = new SshTerminalCleanupObservation(
            entry.reservation, entry.reason, completion, diagnostics);
        return true;
    }

    /**
     * 仅在明确没有接收新任务时撤销尚未绑定的位置。
     *
     * <p>不能因为任务已完成、观察超时或中断而调用本方法。</p>
     *
     * @param entry 本次提交持有的原始位置
     * @return 本次确实撤销位置时返回 true
     * @throws NullPointerException 位置为空
     */
    synchronized boolean rejected(Entry entry) {
        if (!isCurrent(entry) || entry.observation != null) {
            return false;
        }
        registered.remove(entry.reservation.operationId());
        return true;
    }

    /**
     * 返回包含待绑定位置的不可变快照，供所有者在锁外逐项观察。
     *
     * @return 当前原始位置的快照
     */
    synchronized List<Entry> snapshot() {
        return List.copyOf(registered.values());
    }

    /**
     * 在锁外观察结果，并原子取得本次已完成结果的消费权。
     *
     * @param entry 快照中的原始位置
     * @return 本次取得的完成结果；未就绪、已被消费或位置失效时为空
     * @throws NullPointerException 位置为空
     * @throws RuntimeException     观察或诊断故障，位置保留供所有者继续处理
     */
    Optional<Completed> collect(Entry entry) {
        SshTerminalCleanupObservation observation;
        synchronized (this) {
            if (!isCurrent(entry)) {
                return Optional.empty();
            }
            observation = entry.observation;
        }
        if (observation == null) {
            return Optional.empty();
        }

        Optional<Outcome> outcome = observation.poll();
        if (outcome.isEmpty()) {
            return Optional.empty();
        }
        Completed completed = new Completed(
            entry.reservation, entry.reason, outcome.orElseThrow());

        synchronized (this) {
            if (!isCurrent(entry) || entry.observation != observation) {
                return Optional.empty();
            }
            registered.remove(entry.reservation.operationId());
        }
        return Optional.of(completed);
    }

    /**
     * @return 待提交位置和未消费结果的总数
     */
    synchronized int size() {
        return registered.size();
    }

    /**
     * 在锁内核验原始位置，防止迟到回调操作后续登记。
     *
     * @param entry 待核验位置
     * @return 当前仍持有同一个位置对象时返回 true
     * @throws NullPointerException 位置为空
     */
    private boolean isCurrent(Entry entry) {
        Objects.requireNonNull(entry, "Cleanup result entry must not be null");
        return registered.get(entry.reservation.operationId()) == entry;
    }

    /**
     * 单次提交的独占结果位置，可变观察引用只在登记组件锁内访问。
     */
    static final class Entry {

        /**
         * 本次提交对应的原始流预留。
         */
        private final Reservation reservation;

        /**
         * 本次服务端关闭原因。
         */
        private final CloseReason reason;

        /**
         * 任务被接收后绑定，未提交或尚未返回句柄时为空。
         */
        private @Nullable SshTerminalCleanupObservation observation;

        private Entry(Reservation reservation, CloseReason reason) {
            this.reservation = reservation;
            this.reason = reason;
        }

        /**
         * @return 本次提交使用的原始流预留
         */
        Reservation reservation() {
            return reservation;
        }

        /**
         * @return 本次服务端关闭原因
         */
        CloseReason reason() {
            return reason;
        }

        @Override
        public String toString() {
            return "TerminalCleanupResultEntry[redacted]";
        }
    }

    /**
     * 只交付一次的安全结果，不携带 Future 或原始异常。
     *
     * @param reservation 本次任务对应的原始流预留
     * @param reason      本次服务端关闭原因
     * @param outcome     已经观察完成的成功或已诊断失败
     */
    record Completed(
        Reservation reservation, CloseReason reason, Outcome outcome) {

        Completed {
            Objects.requireNonNull(reservation, "Stream reservation must not be null");
            Objects.requireNonNull(reason, "Cleanup reason must not be null");
            Objects.requireNonNull(outcome, "Cleanup outcome must not be null");
        }

        @Override
        public String toString() {
            return "TerminalCleanupResult[redacted]";
        }
    }
}
