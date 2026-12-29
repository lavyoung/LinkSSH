package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;

import static com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamState.*;

/**
 * 管理一次终端数据流的打开、绑定期限和关闭协调。
 *
 * <p>流状态由注册表在同一把锁内访问。
 * 等待和通知在锁外进行。
 * 实际 SSH 通道由 Execution 持有。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStream {

    /**
     * 本次打开操作持有的原始预留。
     */
    private final Reservation reservation;
    /**
     * 当前终端流的生命周期状态。
     */
    private SshTerminalStreamState state = OPENING;
    /**
     * Execution 成功打开后分配的终端标识。
     */
    private SshTerminalId terminalId;
    /**
     * 进入等待绑定状态时的单调时钟读数。
     */
    private long attachStartedNanos;
    /**
     * 等待绑定与握手共享的纳秒预算。
     */
    private long attachTimeoutNanos;
    /**
     * 本轮数据流关闭的执行权及共享结果。
     * 首次有效关闭请求到达之前为空。
     */
    private CloseAttempt closeAttempt;
    /**
     * 当前候选或活动连接的原始绑定对象，只在注册表锁内访问。
     */
    private Attachment attachment;
    /**
     * 尚未解决的清理故障。
     *
     * <p>保留原始异常及关联故障，供内部诊断和后续清理使用。
     * 禁止直接写入普通日志或对外响应。</p>
     */
    private Throwable cleanupFailure;
    /**
     * 当前终端是否仅供内部补偿清理。
     *
     * <p>尚未发布的终端不得参与客户端绑定，
     * 即使后续发生清理重试，也不能恢复为可交互终端。</p>
     */
    private boolean cleanupOnly;

    /**
     * 根据打开预留创建终端流。
     *
     * @param reservation 注册表分配的原始预留
     * @throws NullPointerException 当预留为空时抛出
     */
    SshTerminalStream(Reservation reservation) {
        this.reservation = Objects.requireNonNull(reservation, "Stream reservation must not be null");
    }

    /**
     * 返回本次打开持有的原始预留。
     *
     * @return 不可变的打开预留
     */
    Reservation reservation() {
        return reservation;
    }

    /**
     * 返回当前生命周期状态。
     *
     * @return 当前流状态
     */
    SshTerminalStreamState state() {
        return state;
    }

    /**
     * 返回已经登记的实际终端标识。
     *
     * @return 已登记的终端标识，尚未打开时为空
     */
    Optional<SshTerminalId> terminalId() {
        return Optional.ofNullable(terminalId);
    }

    /**
     * 判断当前终端是否仅供内部补偿清理。
     *
     * @return 仅允许内部清理时返回 true
     */
    boolean cleanupOnly() {
        return cleanupOnly;
    }

    /**
     * 接收实际终端打开结果并进入等待绑定状态。
     *
     * @param opened       Execution 返回的成功打开结果
     * @param nowNanos     当前单调时钟读数
     * @param timeoutNanos 等待绑定与握手共享的正数纳秒预算
     * @throws NullPointerException     当打开结果为空时抛出
     * @throws IllegalArgumentException 当父连接不匹配或预算非法时抛出
     * @throws IllegalStateException    当流已离开打开状态时抛出
     */
    void markOpened(SshTerminalManagement.Opened opened, long nowNanos, long timeoutNanos) {
        requireOpeningResult(opened);

        if (timeoutNanos <= 0) {
            throw new IllegalArgumentException("Attach timeout must be positive");
        }

        this.terminalId = opened.terminalId();
        this.attachStartedNanos = nowNanos;
        this.attachTimeoutNanos = timeoutNanos;
        this.state = WAITING_ATTACH;
    }

    /**
     * 接收无法发布的终端并直接进入补偿清理。
     *
     * <p>注册表须在同一把锁内提前核对原始预留，
     * 并确认终端标识未被其他流占用。
     * 补偿终端不进入等待绑定阶段。</p>
     *
     * @param opened 本次操作已经取得但未发布的终端
     * @return 首轮补偿清理的独占执行权
     * @throws NullPointerException     当打开结果为空时抛出
     * @throws IllegalStateException    当流已离开打开阶段时抛出
     * @throws IllegalArgumentException 当父连接不匹配时抛出
     */
    CloseAttempt beginOpenCompensation(SshTerminalManagement.Opened opened) {
        requireOpeningResult(opened);

        terminalId = opened.terminalId();
        cleanupOnly = true;

        return startClose(CloseReason.OPEN_COMPENSATION);
    }

    /**
     * 校验终端打开结果是否属于当前打开操作。
     *
     * <p>正常发布和补偿清理共享该校验。
     * 校验完成前不得修改当前流状态。</p>
     *
     * @param opened Execution 返回的终端打开结果
     * @throws NullPointerException     当打开结果为空时抛出
     * @throws IllegalStateException    当流已离开打开状态时抛出
     * @throws IllegalArgumentException 当父连接不匹配时抛出
     */
    private void requireOpeningResult(SshTerminalManagement.Opened opened) {
        Objects.requireNonNull(opened, "Opened terminal must not be null");
        if (state != OPENING) {
            throw new IllegalStateException("Terminal stream is not opening");
        }
        if (!reservation.sessionId().equals(opened.sessionId())) {
            throw new IllegalArgumentException("SSH session id does not match reservation");
        }
    }

    /**
     * 判断等待绑定或握手是否已经超时。
     *
     * @param nowNanos 与打开登记使用同一来源的单调时钟读数
     * @return 处于待绑定或握手阶段且预算已经耗尽时返回 true
     */
    boolean isAttachExpired(long nowNanos) {
        return (state == WAITING_ATTACH || state == ATTACHING) && nowNanos - attachStartedNanos >= attachTimeoutNanos;
    }

    /**
     * 为唯一候选连接取得绑定资格，不重置原绑定期限。
     *
     * <p>认证、来源及协议检查由握手入口完成；本方法只检查流状态。
     * 返回对象仅在服务端传递，不作为客户端认证凭证。</p>
     *
     * @param nowNanos 当前单调时钟读数
     * @return 本次独占绑定，当前不可绑定时为空
     */
    Optional<Attachment> beginAttach(long nowNanos) {
        if (state != WAITING_ATTACH || cleanupOnly || isAttachExpired(nowNanos)) {
            return Optional.empty();
        }
        attachment = new Attachment(reservation, terminalId, UUID.randomUUID());
        state = ATTACHING;
        return Optional.of(attachment);
    }

    /**
     * 握手成功并再次验证身份后，确认同一候选连接进入活动状态。
     *
     * @param candidate 服务端保存的原始绑定对象
     * @param nowNanos  当前单调时钟读数
     * @return 本次首次激活成功时返回 true，迟到、重复或到期时返回 false
     * @throws NullPointerException 绑定对象为空
     */
    boolean completeAttach(Attachment candidate, long nowNanos) {
        if (!isCurrentAttachment(candidate) || isAttachExpired(nowNanos)) {
            return false;
        }
        state = ACTIVE;
        return true;
    }

    /**
     * 握手失败时仅撤销本候选绑定，原有截止时间不变。
     *
     * <p>已经到期的绑定保留原状态，交由超时关闭流程处理。
     * 活动连接不能通过此方法回到等待绑定状态。</p>
     *
     * @param candidate 服务端保存的原始绑定对象
     * @param nowNanos  当前单调时钟读数
     * @return 本次撤销成功时返回 true，失效或已离开握手阶段时返回 false
     * @throws NullPointerException 绑定对象为空
     */
    boolean abortAttach(Attachment candidate, long nowNanos) {
        if (!isCurrentAttachment(candidate) || isAttachExpired(nowNanos)) {
            return false;
        }
        attachment = null;
        state = WAITING_ATTACH;
        return true;
    }

    /**
     * 在注册表锁内校验握手代次，等值复制品不能取得原对象的权限。
     *
     * @param candidate 待核验的原始绑定对象
     * @return 仍由该原始对象独占握手阶段时返回 true
     * @throws NullPointerException 绑定对象为空
     */
    private boolean isCurrentAttachment(Attachment candidate) {
        Objects.requireNonNull(candidate, "Terminal attachment must not be null");
        return state == ATTACHING && attachment == candidate;
    }

    /**
     * 在注册表锁内决定首次关闭、等待或受控重试。
     *
     * <p>首次有效请求取得执行权，关闭期间的其他请求共享本轮结果。
     * 清理失败后仅允许显式关闭或应用停机发起新一轮清理。</p>
     *
     * @param reason   本次关闭请求的来源，停机资格由注册表校验
     * @param nowNanos 持锁后取得的单调时钟读数
     * @return 新一轮执行权、已有轮次的等待入口，或条件不满足时的空结果
     * @throws NullPointerException 当关闭原因为空时抛出
     */
    Optional<CloseDecision> beginClose(CloseReason reason, long nowNanos) {
        Objects.requireNonNull(reason, "Stream close reason must not be null");

        // 第一部分保证首次补偿必须通过 beginOpenCompensation() 取得真实打开结果。
        // 第二部分限制未发布终端的后续清理来源。本次选择只允许停机流程重试，因为客户端从未取得该终端的可用登记。
        if (reason == CloseReason.OPEN_COMPENSATION || (cleanupOnly && reason != CloseReason.SHUTDOWN)) {
            return Optional.empty();
        }

        switch (state) {
            case CLOSING -> {
                return Optional.of(closeAttempt.waiter());
            }
            case WAITING_ATTACH, ATTACHING, ACTIVE -> {
                if (reason == CloseReason.ATTACH_TIMEOUT && !isAttachExpired(nowNanos)) {
                    return Optional.empty();
                }
            }
            case CLEANUP_FAILED -> {
                if (reason != CloseReason.EXPLICIT && reason != CloseReason.SHUTDOWN) {
                    return Optional.empty();
                }
                if (!closeAttempt.failurePublished()) {
                    return Optional.of(closeAttempt.waiter());
                }
            }
            default -> {
                return Optional.empty();
            }
        }

        return Optional.of(startClose(reason));
    }

    /**
     * 为已经取得关闭资格的请求创建独立执行权。
     *
     * <p>调用方负责校验当前状态及触发条件。
     * 每轮关闭均使用独立的共享结果。</p>
     *
     * @param reason 本轮首次关闭原因
     * @return 本轮独占的关闭执行权
     */
    private CloseAttempt startClose(CloseReason reason) {
        closeAttempt = new CloseAttempt(reason);
        state = CLOSING;

        return closeAttempt;
    }

    /**
     * 返回最近一次尚未解决的清理故障。
     *
     * @return 原始清理故障，不存在时返回空
     */
    Optional<Throwable> cleanupFailure() {
        return Optional.ofNullable(cleanupFailure);
    }

    /**
     * 在注册表锁内确认本轮全部清理已经完成。
     *
     * @param attempt 执行方取得的本轮关闭对象
     * @return 本次成功转入 CLOSED 时返回 true，过期或重复回调返回 false
     * @throws NullPointerException 当执行权为空时抛出
     */
    boolean markClosed(CloseAttempt attempt) {
        if (!isCurrentClose(attempt)) {
            return false;
        }
        cleanupFailure = null;
        state = CLOSED;
        return true;
    }

    /**
     * 确认本轮清理执行已经结束，但仍有资源未确认释放。
     *
     * <p>保留原始故障和终端登记，等待后续受控清理。</p>
     *
     * @param attempt 执行方取得的本轮关闭对象
     * @param failure 原始清理故障
     * @return 本次成功转入 CLEANUP_FAILED 时返回 true，过期或重复回调返回 false
     * @throws NullPointerException 当执行权或故障为空时抛出
     */
    boolean markCleanupFailed(CloseAttempt attempt, Throwable failure) {
        Objects.requireNonNull(failure, "Close failure must not be null");
        if (!isCurrentClose(attempt)) {
            return false;
        }

        cleanupFailure = failure;
        state = CLEANUP_FAILED;

        return true;
    }

    /**
     * 判断当前执行方是否仍持有本轮关闭执行权。
     *
     * @param attempt 待校验的关闭执行权
     * @return 仍处于关闭阶段且执行权属于本轮时返回 true
     * @throws NullPointerException 当执行权为空时抛出
     */
    private boolean isCurrentClose(CloseAttempt attempt) {
        Objects.requireNonNull(attempt, "Close attempt must not be null");

        return state == CLOSING && closeAttempt == attempt;
    }

    /**
     * 当前待绑定阶段支持的关闭来源。
     */
    enum CloseReason {

        /**
         * 用户显式关闭终端。
         */
        EXPLICIT,

        /**
         * 等待绑定超时。
         */
        ATTACH_TIMEOUT,

        /**
         * 应用停止。
         */
        SHUTDOWN,

        /**
         * 已取得终端打开结果，但无法完成发布。
         */
        OPEN_COMPENSATION
    }

    /**
     * 一次候选数据连接的服务端绑定信息。
     *
     * <p>使用原始对象身份隔离回调代次；connectionId 用于标识连接，
     * 不能单独用作认证或重新取得绑定资格。</p>
     *
     * @param reservation  原始打开预留及可信调用者
     * @param terminalId   实际登记的终端
     * @param connectionId 服务端生成的候选连接标识
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Attachment(Reservation reservation, SshTerminalId terminalId, UUID connectionId) {
        Attachment {
            Objects.requireNonNull(reservation, "Stream reservation must not be null");
            Objects.requireNonNull(terminalId, "Terminal id must not be null");
            Objects.requireNonNull(connectionId, "Connection id must not be null");
        }

        @Override
        public String toString() {
            return "TerminalStreamAttachment[redacted]";
        }
    }

    /**
     * 一次有效关闭请求的互斥结果。
     *
     * <p>调用方只能获得清理执行权或等待入口之一。</p>
     */
    sealed interface CloseDecision permits CloseAttempt, CloseWaiter {

    }

    /**
     * 只允许观察本轮清理结果的等待入口。
     */
    @FunctionalInterface
    non-sealed interface CloseWaiter extends CloseDecision {

        /**
         * 在注册表锁外按当前调用方的剩余预算等待。
         *
         * <p>等待超时或者等待线程被中断时，
         * 不取消实际清理，也不改变共享结果。</p>
         *
         * @param remainingNanos 剩余纳秒预算，非正数时仅检查已有结果
         * @throws InterruptedException 当前等待线程被中断
         * @throws TimeoutException     预算耗尽且尚无结果
         * @throws ExecutionException   本轮清理失败
         */
        void await(long remainingNanos) throws InterruptedException, TimeoutException, ExecutionException;
    }

    /**
     * 一轮数据流关闭的执行权及共享结果。
     *
     * <p>只有首次有效关闭请求方获得本对象。
     * 后续请求方只能取得等待入口。</p>
     */
    static final class CloseAttempt implements CloseDecision {

        /**
         * 首个有效关闭请求的触发原因。
         */
        private final CloseReason reason;

        /**
         * 本轮关闭的共享结果。
         * 不向等待方暴露可修改的 Future。
         */
        private final CompletableFuture<Void> completion = new CompletableFuture<>();

        /**
         * 创建一轮关闭尝试。
         *
         * @param reason 首次关闭原因
         */
        private CloseAttempt(CloseReason reason) {
            this.reason = reason;
        }

        /**
         * 获取本轮首次关闭原因。
         *
         * @return 首次触发原因
         */
        CloseReason reason() {
            return reason;
        }

        /**
         * 创建共享清理结果的只读等待入口。
         *
         * @return 允许限时等待的函数式接口
         */
        private CloseWaiter waiter() {
            return remainingNanos -> {
                try {
                    completion.get(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (CancellationException failure) {
                    throw new ExecutionException(failure);
                }
            };
        }

        /**
         * 判断本轮清理失败结果是否已经发布。
         *
         * <p>仅用于判断失败结果的通知状态，
         * 不替代真实资源清理及任务退出确认。</p>
         *
         * @return 本轮共享结果已经异常完成时返回 true
         */
        private boolean failurePublished() {
            return completion.isCompletedExceptionally();
        }

        /**
         * 在注册表确认收尾成功后，于锁外通知等待方。
         *
         * @return 首次提交结果时返回 true
         */
        boolean succeed() {
            return completion.complete(null);
        }

        /**
         * 在注册表保留失败登记后，于锁外通知等待方。
         *
         * @param failure 原始清理故障
         * @return 首次提交结果时返回 true
         * @throws NullPointerException 当故障为空时抛出
         */
        boolean fail(Throwable failure) {
            return completion.completeExceptionally(Objects.requireNonNull(failure, "Close failure must not be null"));
        }
    }

    /**
     * 返回不包含调用者及终端标识的状态描述。
     *
     * @return 脱敏后的流状态
     */
    @Override
    public String toString() {
        return "SshTerminalStream[state=" + state + "]";
    }
}
