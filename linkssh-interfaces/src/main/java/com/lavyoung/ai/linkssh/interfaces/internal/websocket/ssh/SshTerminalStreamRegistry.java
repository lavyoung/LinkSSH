package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamState.OPENING;

/**
 * 管理终端流操作的容量预留及停止协调。
 *
 * <p>打开网络资源之前先预留额度。
 * 成功打开后继续持有预留，直到所属资源和任务确认清理完成，
 * 不因 HTTP 返回、连接断开或请求取消而直接释放。</p>
 *
 * <p>本组件只维护登记，不执行认证、网络操作或任务取消。
 * 后续终端索引和状态转换在本注册表内继续集中维护，
 * 不对外暴露可修改的索引。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStreamRegistry {

    /**
     * 当前实例允许同时持有的流操作额度。
     */
    private final int capacity;
    /**
     * 按本次打开操作标识保存预留，也是额度计数依据。
     */
    private final Map<UUID, SshTerminalStream> byOperation = new HashMap<>();
    /**
     * 仅索引已发布的终端，指向操作索引中的同一个流。
     */
    private final Map<SshTerminalId, SshTerminalStream> byTerminal = new HashMap<>();
    /**
     * 是否已经停止接受新的预留。
     */
    private boolean stopping;

    /**
     * 创建进程内共享的流注册表。
     *
     * <p>部署装配还须保证流额度不超过 Execution 的终端额度。</p>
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
     * 在打开实际终端之前原子预留额度。
     *
     * <p>认证与父连接访问检查由调用方完成。
     * operationId 由服务端生成，不接受客户端指定。</p>
     *
     * @param callerSessionId 可信认证入口提供的调用者会话
     * @param sessionId       本次准备使用的父 SSH 连接
     * @return 本次独占预留，或停止、容量耗尽的拒绝
     * @throws NullPointerException 当任一参数为空时抛出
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
     * 为原始预留登记打开结果，并从发布时刻开始计算绑定期限。
     *
     * <p>已登记的终端优先识别，避免停止期间把重复回调
     * 当作新资源关闭。</p>
     *
     * @param reservation  打开操作持有的原始预留
     * @param opened       Execution 返回的成功结果
     * @param timeoutNanos 等待绑定与握手共享的正数纳秒预算
     * @return 本次发布结果，只有 PUBLISHED 表示新发布成功
     * @throws NullPointerException     当预留或打开结果为空时抛出
     * @throws IllegalArgumentException 当待发布结果的父连接不匹配或预算非法时抛出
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
     * 根据终端及可信调用者查找原始预留。
     *
     * <p>查询不授予绑定资格。</p>
     *
     * @param callerSessionId 认证入口提供的调用者会话
     * @param terminalId      待查找的终端标识
     * @return 属于该调用者的预留，未知或不属于该调用者时均为空
     * @throws NullPointerException 当任一参数为空时抛出
     */
    synchronized Optional<Reservation> findOwned(UUID callerSessionId, SshTerminalId terminalId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(terminalId, "Terminal id must not be null");
        return Optional.ofNullable(byTerminal.get(terminalId))
            .map(SshTerminalStream::reservation).filter(reservation -> reservation.callerSessionId().equals(callerSessionId));
    }

    /**
     * 在未产生资源或所属资源已经清理完成后释放预留。
     *
     * <p>必须传入 reserve 返回的原对象，等值复制品不具备释放资格。
     * 不得仅因为等待超时、收到取消请求或 HTTP 响应结束而调用。</p>
     *
     * @param reservation 本次打开持有的原始预留
     * @return 实际释放时返回 true，重复或迟到释放返回 false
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
     * 查找仍处于打开阶段且持有原始预留的流。
     *
     * <p>仅允许在持有注册表监视器时调用。</p>
     *
     * @param reservation 打开操作持有的原始预留
     * @return 匹配的打开中流，预留失效时为空
     */
    private Optional<SshTerminalStream> findOpening(Reservation reservation) {
        return Optional.ofNullable(byOperation.get(reservation.operationId()))
            .filter(stream -> stream.reservation() == reservation && stream.state() == OPENING);
    }

    /**
     * 停止接受新预留，并取得仍需收尾的登记快照。
     *
     * <p>不清空索引、不释放额度，也不执行资源关闭。
     * 重复调用返回尚未释放的预留，便于继续观察或清理。</p>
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
     * 停止接收后，在剩余预算内等待所有预留释放。
     *
     * <p>等待期间释放监视器，使清理方能够进入 release。
     * 本方法只观察登记，不取消任务，也不能证明底层任务已退出；
     * 清理方必须在实际收尾完成后才能释放预留。</p>
     *
     * @param timeoutNanos 调用链传入的剩余纳秒预算，非正数表示已耗尽
     * @return 所有预留均已释放时返回 true，预算耗尽时返回 false
     * @throws IllegalStateException 尚未开始停止时抛出
     * @throws InterruptedException  等待中断时传播，由调用方处理清理及中断标记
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
     * 返回当前仍持有的额度数量。
     *
     * @return 尚未释放的预留数量
     */
    synchronized int size() {
        return byOperation.size();
    }

    /**
     * 打开预留的互斥结果，不作为 HTTP 响应对象。
     */
    sealed interface ReservationResult permits Rejection, Reservation {

    }

    /**
     * 本次打开操作的独占预留。
     *
     * <p>operationId 用于关联本次操作，不作为认证凭证。
     * 原对象身份用于隔离等值复制品及迟到释放。</p>
     *
     * @param operationId     服务端生成的本次操作标识
     * @param callerSessionId 可信调用者会话
     * @param sessionId       父 SSH 连接
     */
    record Reservation(UUID operationId, UUID callerSessionId, SshSessionId sessionId) implements ReservationResult {
        /**
         * 校验预留身份的完整性。
         *
         * @throws NullPointerException 当任一标识为空时抛出
         */
        Reservation {
            Objects.requireNonNull(operationId, "Operation id must not be null");
            Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
            Objects.requireNonNull(sessionId, "SSH session id must not be null");
        }

        /**
         * 避免普通对象日志输出会话及资源标识。
         *
         * @return 固定的脱敏描述
         */
        @Override
        public String toString() {
            return "TerminalStreamReservation[redacted]";
        }
    }

    /**
     * 未产生实际终端资源的预留拒绝。
     */
    enum Rejection implements ReservationResult {

        /**
         * 服务已经开始停止，不再接受新打开操作。
         */
        STOPPING,

        /**
         * 所有流额度均已占用，本次没有创建预留。
         */
        CAPACITY_EXCEEDED
    }

    /**
     * 打开之后的登记结果。
     */
    enum Publication {

        /**
         * 已首次发布，可以进入等待绑定阶段。
         */
        PUBLISHED,

        /**
         * 已有流持有此终端，禁止覆盖或据此关闭终端。
         */
        ALREADY_INDEXED,

        /**
         * 原始预留不存在、身份不符或已离开打开阶段。
         */
        STALE_RESERVATION,

        /**
         * 注册表已停止接收新的打开结果。
         */
        STOPPING
    }
}
