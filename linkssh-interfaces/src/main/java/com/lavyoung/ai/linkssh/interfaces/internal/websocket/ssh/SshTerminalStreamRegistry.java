package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseDecision;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamState.OPENING;

/**
 * 在同一把锁内维护流额度、索引和关闭执行权。
 *
 * <p>网络操作、等待关闭结果及通知等待方均在锁外进行。
 * 真实终端通道由 Execution 持有。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStreamRegistry {

    /**
     * 传输层允许同时持有的流额度。
     */
    private final int capacity;

    /**
     * 所有未释放的操作，作为唯一计数依据。
     */
    private final Map<UUID, SshTerminalStream> byOperation = new HashMap<>();

    /**
     * 已发布终端的反向索引，与操作索引持有同一个流。
     */
    private final Map<SshTerminalId, SshTerminalStream> byTerminal = new HashMap<>();

    /**
     * 停止后拒绝新预留及发布，仍允许关闭。
     */
    private boolean stopping;

    /**
     * 创建进程内共享的流注册表。
     *
     * @param capacity 正数流额度
     * @throws IllegalArgumentException 当额度不是正数时抛出
     */
    SshTerminalStreamRegistry(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Terminal stream capacity must be positive");
        }
        this.capacity = capacity;
    }

    /**
     * 在实际打开终端前预留流额度。
     *
     * @param callerSessionId 可信调用者会话
     * @param sessionId       父 SSH 连接
     * @return 原始预留或拒绝原因
     * @throws NullPointerException 当任一标识为空时抛出
     */
    synchronized ReservationResult reserve(UUID callerSessionId, SshSessionId sessionId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(sessionId, "SSH session id must not be null");

        if (stopping) {
            return Rejection.STOPPING;
        }

        if (byOperation.size() >= capacity) {
            return Rejection.CAPACITY_EXCEEDED;
        }

        UUID operationId;
        do {
            operationId = UUID.randomUUID();
        } while (byOperation.containsKey(operationId));

        Reservation reservation = new Reservation(operationId, callerSessionId, sessionId);
        byOperation.put(operationId, new SshTerminalStream(reservation));

        return reservation;
    }

    /**
     * 原子发布终端，并从发布时刻开始计算绑定期限。
     *
     * @param reservation  本次打开的原始预留
     * @param opened       Execution 交付的终端
     * @param timeoutNanos 绑定与握手共享的纳秒预算
     * @return 发布结果，重复标识不得覆盖原登记
     * @throws NullPointerException     当预留或结果为空时抛出
     * @throws IllegalArgumentException 当待发布结果的父连接或预算非法时抛出
     */
    synchronized Publication publishOpened(Reservation reservation, SshTerminalManagement.Opened opened, long timeoutNanos) {
        Objects.requireNonNull(reservation, "Stream reservation must not be null");
        Objects.requireNonNull(opened, "Opened terminal must not be null");

        if (byTerminal.containsKey(opened.terminalId())) {
            return Publication.ALREADY_INDEXED;
        }

        if (stopping) {
            return Publication.STOPPING;
        }

        Optional<SshTerminalStream> current = findOpening(reservation);

        if (current.isEmpty()) {
            return Publication.STALE_RESERVATION;
        }

        SshTerminalStream stream = current.orElseThrow();

        stream.markOpened(opened, System.nanoTime(), timeoutNanos);
        byTerminal.put(opened.terminalId(), stream);

        return Publication.PUBLISHED;
    }

    /**
     * 根据终端标识查找属于当前调用者的流预留。
     *
     * @param callerSessionId 可信调用者会话
     * @param terminalId      目标终端
     * @return 属于当前调用者的预留，未知或归属不符时均为空
     * @throws NullPointerException 当任一标识为空时抛出
     */
    synchronized Optional<Reservation> findOwned(UUID callerSessionId, SshTerminalId terminalId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(terminalId, "Terminal id must not be null");

        return Optional.ofNullable(byTerminal.get(terminalId))
            .map(SshTerminalStream::reservation)
            .filter(entry -> entry.callerSessionId().equals(callerSessionId));
    }

    /**
     * 处理用户显式关闭请求。
     *
     * <p>归属检查与关闭决定在同一把锁内完成，
     * 避免查询完成后登记发生变化。</p>
     *
     * @param callerSessionId 认证入口提供的调用者会话
     * @param terminalId      请求关闭的终端
     * @return 本轮关闭信息，未知、无权或当前不能关闭时为空
     * @throws NullPointerException 当任一标识为空时抛出
     */
    synchronized Optional<CloseHandle> beginClose(UUID callerSessionId, SshTerminalId terminalId) {
        return findOwned(callerSessionId, terminalId)
            .flatMap(entry -> beginClose(entry, CloseReason.EXPLICIT));
    }

    /**
     * 复核原始预留和终端索引，分配执行权或等待入口。
     *
     * <p>用于显式关闭、绑定超时和应用停止。
     * 仅完成关闭资格判断，不执行实际清理。</p>
     *
     * @param reservation 注册表提供的原始预留
     * @param reason      内部触发原因，停机关闭须先调用 beginShutdown
     * @return 本轮关闭信息，预留失效、尚未发布或触发条件不满足时为空
     * @throws NullPointerException  当预留或原因为空时抛出
     * @throws IllegalStateException 当两个索引指向不同的流时抛出
     */
    synchronized Optional<CloseHandle> beginClose(Reservation reservation, CloseReason reason) {
        Objects.requireNonNull(reservation, "Stream reservation must not be null");
        Objects.requireNonNull(reason, "Stream close reason must not be null");

        if (reason == CloseReason.SHUTDOWN && !stopping) {
            return Optional.empty();
        }

        Optional<SshTerminalStream> current = findCurrent(reservation);

        if (current.isEmpty()) {
            return Optional.empty();
        }

        SshTerminalStream stream = current.orElseThrow();
        Optional<SshTerminalId> published = stream.terminalId();

        if (published.isEmpty()) {
            return Optional.empty();
        }

        SshTerminalId terminalId = published.orElseThrow();

        if (byTerminal.get(terminalId) != stream) {
            throw new IllegalStateException("Terminal stream indexes disagree");
        }

        return stream.beginClose(reason, System.nanoTime())
            .map(decision -> new CloseHandle(reservation, terminalId, decision));
    }

    /**
     * 仅在没有遗留资源或补偿已完成时撤销未发布的预留。
     *
     * @param reservation 原始预留
     * @return 本次确实释放额度时返回 true
     * @throws NullPointerException 当预留为空时抛出
     */
    synchronized boolean release(Reservation reservation) {
        Objects.requireNonNull(reservation, "Stream reservation must not be null");

        if (findOpening(reservation).isEmpty()) {
            return false;
        }

        byOperation.remove(reservation.operationId());
        notifyAll();

        return true;
    }

    /**
     * 查找与原始预留匹配的当前流。
     *
     * <p>仅允许在注册表锁内调用。
     * 等值复制品和迟到的旧对象均不能操作当前流。</p>
     *
     * @param reservation 本次操作持有的原始预留
     * @return 当前有效的流，预留失效时为空
     */
    private Optional<SshTerminalStream> findCurrent(Reservation reservation) {
        return Optional.ofNullable(byOperation.get(reservation.operationId()))
            .filter(stream -> stream.reservation() == reservation);
    }

    /**
     * 查找仍处于打开阶段的当前流。
     *
     * @param reservation 本次打开持有的原始预留
     * @return 当前打开中的流，身份或状态不符时为空
     */
    private Optional<SshTerminalStream> findOpening(Reservation reservation) {
        return findCurrent(reservation)
            .filter(stream -> stream.state() == OPENING);
    }

    /**
     * 停止接收新操作，并返回尚未释放的预留。
     *
     * @return 当前预留的不可变快照
     */
    synchronized List<Reservation> beginShutdown() {
        stopping = true;

        return byOperation.values().stream()
            .map(SshTerminalStream::reservation)
            .toList();
    }

    /**
     * 在剩余预算内等待所有登记释放。
     *
     * @param timeoutNanos 停机剩余纳秒预算
     * @return 全部登记已释放时返回 true，超时不主动释放
     * @throws IllegalStateException 尚未开始停止时抛出
     * @throws InterruptedException  等待中断时传播
     */
    synchronized boolean awaitEmpty(long timeoutNanos) throws InterruptedException {
        if (!stopping) {
            throw new IllegalStateException("Stream registry must begin shutdown before waiting");
        }

        long started = System.nanoTime();
        long remaining = timeoutNanos;

        while (!byOperation.isEmpty()) {
            if (remaining <= 0) {
                return false;
            }

            TimeUnit.NANOSECONDS.timedWait(this, remaining);
            remaining = timeoutNanos - (System.nanoTime() - started);
        }

        return true;
    }

    /**
     * 返回当前占用的流额度。
     *
     * @return 尚未释放的流数量
     */
    synchronized int size() {
        return byOperation.size();
    }

    /**
     * 锁外处理关闭所需的内部信息，不向客户端返回。
     *
     * @param reservation 原始操作及可信调用者
     * @param terminalId  实际登记的终端标识
     * @param decision    本轮执行权或等待入口
     */
    record CloseHandle(Reservation reservation, SshTerminalId terminalId, CloseDecision decision) {

        CloseHandle {
            Objects.requireNonNull(reservation, "Stream reservation must not be null");
            Objects.requireNonNull(terminalId, "Terminal id must not be null");
            Objects.requireNonNull(decision, "Close decision must not be null");
        }

        @Override
        public String toString() {
            return "TerminalStreamCloseHandle[redacted]";
        }
    }

    /**
     * 打开预留的互斥结果。
     */
    sealed interface ReservationResult permits Rejection, Reservation {

    }

    /**
     * 单次打开操作的独占预留。
     *
     * @param operationId     服务端生成的操作标识
     * @param callerSessionId 可信调用者会话
     * @param sessionId       父 SSH 连接
     */
    record Reservation(UUID operationId, UUID callerSessionId, SshSessionId sessionId)
        implements ReservationResult {

        Reservation {
            Objects.requireNonNull(operationId, "Operation id must not be null");
            Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
            Objects.requireNonNull(sessionId, "SSH session id must not be null");
        }

        @Override
        public String toString() {
            return "TerminalStreamReservation[redacted]";
        }
    }

    /**
     * 打开之前的预留拒绝原因。
     */
    enum Rejection implements ReservationResult {

        /**
         * 服务已经开始停止。
         */
        STOPPING,

        /** 流额度已耗尽。 */
        CAPACITY_EXCEEDED
    }

    /**
     * 实际终端打开后的登记结果。
     */
    enum Publication {

        /** 首次发布成功。 */
        PUBLISHED,

        /** 终端已登记，禁止覆盖或误关闭已有资源。 */
        ALREADY_INDEXED,

        /** 原始预留已经失效。 */
        STALE_RESERVATION,

        /** 注册表已停止接收新的打开结果。 */
        STOPPING
    }
}
