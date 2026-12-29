package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseDecision;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import org.jspecify.annotations.Nullable;
import org.springframework.web.socket.WebSocketSession;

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
     * 终端反向索引，与操作索引持有同一个流对象。
     *
     * <p>同时包含正常发布终端及仅供内部补偿清理的终端。
     * 客户端访问时必须额外检查终端的可见性。</p>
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
    synchronized Publication publishOpened(
        Reservation reservation, SshTerminalManagement.Opened opened, long timeoutNanos) {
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
     * 登记由本次打开操作取得但无法正常发布的终端。
     *
     * <p>补偿登记复用原始操作预留及流额度，不创建新的预留。
     * 应用进入停止阶段后，仍然允许接收已经打开的终端进行清理。
     * 实际资源回收由执行方在注册表锁外完成。</p>
     *
     * @param reservation 仍处于 OPENING 阶段的原始预留
     * @param opened      本次 Execution 调用交付的终端
     * @return 补偿清理执行句柄，标识冲突或预留失效时为空
     * @throws NullPointerException     当预留或打开结果为空时抛出
     * @throws IllegalArgumentException 当待接收结果的父连接不匹配时抛出
     */
    synchronized Optional<CloseHandle> beginOpenCompensation(
        Reservation reservation, SshTerminalManagement.Opened opened) {
        Objects.requireNonNull(reservation, "Stream reservation must not be null");
        Objects.requireNonNull(opened, "Opened terminal must not be null");

        SshTerminalId terminalId = opened.terminalId();
        if (byTerminal.containsKey(terminalId)) {
            return Optional.empty();
        }
        Optional<SshTerminalStream> current = findOpening(reservation);
        if (current.isEmpty()) {
            return Optional.empty();
        }
        SshTerminalStream stream = current.orElseThrow();
        SshTerminalStream.CloseAttempt attempt = stream.beginOpenCompensation(opened);
        byTerminal.put(terminalId, stream);
        return Optional.of(new CloseHandle(reservation, terminalId, attempt));
    }

    /**
     * 查询属于当前调用者的已发布终端流。
     *
     * <p>仅供内部补偿清理的终端不对客户端可见。
     * 未知终端、归属不符及补偿终端统一返回空结果。</p>
     *
     * @param callerSessionId 可信调用者会话
     * @param terminalId      目标终端标识
     * @return 当前调用者可访问的流预留，不可访问时为空
     * @throws NullPointerException 当任一标识为空时抛出
     */
    synchronized Optional<Reservation> findOwned(UUID callerSessionId, SshTerminalId terminalId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(terminalId, "Terminal id must not be null");

        return Optional.ofNullable(byTerminal.get(terminalId))
            .filter(stream -> !stream.cleanupOnly())
            .map(SshTerminalStream::reservation)
            .filter(entry -> entry.callerSessionId().equals(callerSessionId));
    }

    /**
     * 为已认证调用者原子预留唯一候选绑定。
     *
     * <p>未知、无权、已到期、已有候选、活动中及停止接入统一返回空结果。
     * 身份有效性、Origin 和协议版本仍由握手入口在锁外检查。</p>
     *
     * @param callerSessionId 可信认证入口提供的会话身份
     * @param terminalId      待绑定的终端
     * @return 仅供服务端保存的原始绑定对象，不可绑定时为空
     * @throws NullPointerException 任一标识为空
     */
    synchronized Optional<SshTerminalStream.Attachment> beginAttach(UUID callerSessionId, SshTerminalId terminalId) {
        Optional<Reservation> owned = findOwned(callerSessionId, terminalId);
        if (stopping) {
            return Optional.empty();
        }
        return owned.flatMap(this::findIndexed)
            .flatMap(stream -> stream.beginAttach(System.nanoTime()));
    }

    /**
     * 握手成功并再次验证身份后，原子接管连接并激活同一绑定。
     *
     * @param attachment 握手入口保存的原始绑定对象
     * @param session    本候选的原始数据连接
     * @return 本次首次激活成功时返回 true
     * @throws NullPointerException 绑定对象或连接为空
     */
    synchronized boolean completeAttach(SshTerminalStream.Attachment attachment, WebSocketSession session) {
        Objects.requireNonNull(attachment, "Terminal attachment must not be null");
        Objects.requireNonNull(session, "WebSocket session must not be null");
        if (stopping) {
            return false;
        }
        return findAttachment(attachment)
            .map(stream -> stream.completeAttach(attachment, session, System.nanoTime()))
            .orElse(false);
    }

    /**
     * 原子核验关闭回调归属，停止接入后仍接收已有连接的关闭事实。
     *
     * @param attachment 原始绑定
     * @param session    原始数据连接
     * @return 供服务在锁外完成通知的连接，未知、旧代次或未激活时为空
     * @throws NullPointerException 任一参数为空
     */
    synchronized Optional<SshTerminalStream.Connection> connectionClosed(SshTerminalStream.Attachment attachment,
                                                                         WebSocketSession session) {
        Objects.requireNonNull(attachment, "Terminal attachment must not be null");
        Objects.requireNonNull(session, "WebSocket session must not be null");

        return findAttachment(attachment)
            .flatMap(stream -> stream.connectionClosed(attachment, session, System.nanoTime()));
    }

    /**
     * 握手失败时撤销本次绑定，不能撤销新连接或恢复活动连接。
     *
     * @param attachment 握手入口保存的原始绑定对象
     * @return 本次成功恢复原等待绑定状态时返回 true
     * @throws NullPointerException 绑定对象为空
     */
    synchronized boolean abortAttach(SshTerminalStream.Attachment attachment) {
        Objects.requireNonNull(attachment, "Terminal attachment must not be null");
        if (stopping) {
            return false;
        }
        return findAttachment(attachment)
            .map(stream -> stream.abortAttach(attachment, System.nanoTime()))
            .orElse(false);
    }

    /**
     * 在注册表锁内复核绑定所属的原始操作及终端双索引。
     *
     * @param attachment 服务端保存的绑定对象
     * @return 对应流，原始操作失效或终端不匹配时为空
     */
    private Optional<SshTerminalStream> findAttachment(SshTerminalStream.Attachment attachment) {
        return findIndexed(attachment.reservation())
            .filter(stream -> stream.terminalId().orElseThrow().equals(attachment.terminalId()));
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
     * @param reservation 注册表提供的原始预留
     * @param reason      内部触发原因
     * @return 本轮关闭信息，预留失效或触发条件不满足时为空
     * @throws NullPointerException  当预留或原因为空时抛出
     * @throws IllegalStateException 当两个索引指向不同的流时抛出
     */
    synchronized Optional<CloseHandle> beginClose(Reservation reservation, CloseReason reason) {
        Objects.requireNonNull(reservation, "Stream reservation must not be null");
        Objects.requireNonNull(reason, "Stream close reason must not be null");

        if (reason == CloseReason.SHUTDOWN && !stopping) {
            return Optional.empty();
        }

        Optional<SshTerminalStream> current = findIndexed(reservation);
        if (current.isEmpty()) {
            return Optional.empty();
        }

        SshTerminalStream stream = current.orElseThrow();
        SshTerminalId terminalId = stream.terminalId().orElseThrow();
        return stream.beginClose(reason, System.nanoTime())
            .map(decision -> new CloseHandle(reservation, terminalId, decision));
    }

    /**
     * 提交已经确认完成的终端流关闭结果。
     *
     * @param handle 本轮执行方的关闭句柄
     * @return 本次提交成功时返回 true，等待方或过期回调返回 false
     * @throws NullPointerException  当关闭句柄为空时抛出
     * @throws IllegalStateException 当索引不一致或结果已被提前通知时抛出
     */
    boolean completeClose(CloseHandle handle) {
        return finishClose(handle, null);
    }

    /**
     * 提交本轮清理失败结果，保留登记及原始故障。
     *
     * @param handle  本轮执行方的关闭句柄
     * @param failure 原始清理故障
     * @return 本次登记失败结果时返回 true，等待方或过期回调返回 false
     * @throws NullPointerException  当关闭句柄或故障为空时抛出
     * @throws IllegalStateException 当索引不一致或结果已被提前通知时抛出
     */
    boolean failClose(CloseHandle handle, Throwable failure) {
        return finishClose(handle, Objects.requireNonNull(failure, "Close failure must not be null"));
    }

    /**
     * 统一提交关闭结果，在锁内更新登记，在锁外通知等待方。
     *
     * <p>调用方进入本方法前不得持有注册表锁。
     * 只有当前关闭执行方可以提交结果。</p>
     *
     * @param handle  本轮关闭句柄
     * @param failure 原始清理故障，成功时为空
     * @return 本次结果被接受时返回 true
     * @throws NullPointerException  当关闭句柄为空时抛出
     * @throws IllegalStateException 当索引不一致或结果已被提前通知时抛出
     */
    private boolean finishClose(CloseHandle handle, @Nullable Throwable failure) {
        Objects.requireNonNull(handle, "Close handle must not be null");

        if (!(handle.decision() instanceof SshTerminalStream.CloseAttempt attempt)) {
            return false;
        }
        synchronized (this) {
            Optional<SshTerminalStream> current = findIndexed(handle.reservation());
            if (current.isEmpty()) {
                return false;
            }
            SshTerminalStream stream = current.orElseThrow();
            if (!handle.terminalId().equals(stream.terminalId().orElseThrow())) {
                return false;
            }
            if (failure == null) {
                if (!stream.markClosed(attempt)) {
                    return false;
                }

                byTerminal.remove(handle.terminalId());
                removeOperation(handle.reservation());
            } else if (!stream.markCleanupFailed(attempt, failure)) {
                return false;
            }
        }

        boolean notified = failure == null ? attempt.succeed() : attempt.fail(failure);
        if (!notified) {
            throw new IllegalStateException("Close result was already signalled", failure);
        }
        return true;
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
        removeOperation(reservation);
        return true;
    }

    /**
     * 移除操作登记并归还流额度。
     *
     * <p>仅允许在注册表锁内且原始预留已核验后调用。
     * 最后一条登记移除后唤醒等待清空的停机线程。</p>
     *
     * @param reservation 已核验的原始预留
     */
    private void removeOperation(Reservation reservation) {
        byOperation.remove(reservation.operationId());

        if (byOperation.isEmpty()) {
            notifyAll();
        }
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
     * 在注册表锁内复核原始预留及终端双索引。
     *
     * <p>包含正常发布终端和仅供内部清理的终端。
     * 本方法仅验证登记一致性，不提供客户端访问授权。</p>
     *
     * @param reservation 原始打开预留
     * @return 已建立双索引的流，预留失效或尚未取得终端时为空
     * @throws IllegalStateException 当两个索引指向不同的流时抛出
     */
    private Optional<SshTerminalStream> findIndexed(Reservation reservation) {
        Optional<SshTerminalStream> current = findCurrent(reservation);
        Optional<SshTerminalId> id = current.flatMap(SshTerminalStream::terminalId);

        if (id.isEmpty()) {
            return Optional.empty();
        }

        if (byTerminal.get(id.orElseThrow()) != current.orElseThrow()) {
            throw new IllegalStateException("Terminal stream indexes disagree");
        }
        return current;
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
     * 查询已经超过绑定期限的原始预留，供生命周期检查在锁外处理。
     *
     * <p>在同一把锁内使用单调时钟判断期限，返回不可变快照。
     * 查询不取得关闭执行权，不修改状态或释放额度；执行清理前仍须通过
     * beginClose 复核原始预留及当前关闭条件。停止后由停机流程统一清理。</p>
     *
     * @return 当前超时流的原始预留快照，没有候选或已停止时为空列表
     */
    synchronized List<Reservation> findAttachTimeoutCandidates() {
        if (stopping) {
            return List.of();
        }

        long nowNanos = System.nanoTime();
        return byOperation.values().stream()
            .filter(stream -> stream.isAttachExpired(nowNanos))
            .map(SshTerminalStream::reservation)
            .toList();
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

        /**
         * 流额度已耗尽。
         */
        CAPACITY_EXCEEDED
    }

    /**
     * 实际终端打开后的登记结果。
     */
    enum Publication {

        /**
         * 首次发布成功。
         */
        PUBLISHED,

        /**
         * 终端已登记，禁止覆盖或误关闭已有资源。
         */
        ALREADY_INDEXED,

        /**
         * 原始预留已经失效。
         */
        STALE_RESERVATION,

        /**
         * 注册表已停止接收新的打开结果。
         */
        STOPPING
    }
}
