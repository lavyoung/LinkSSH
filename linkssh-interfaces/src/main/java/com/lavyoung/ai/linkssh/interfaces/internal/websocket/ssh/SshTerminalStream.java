package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;

import java.util.Objects;
import java.util.Optional;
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
     * 尚未解决的清理故障。
     *
     * <p>保留原始异常及关联故障，供内部诊断和后续清理使用。
     * 禁止直接写入普通日志或对外响应。</p>
     */
    private Throwable cleanupFailure;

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
        Objects.requireNonNull(opened, "Opened terminal must not be null");

        if (state != OPENING) {
            throw new IllegalStateException("Terminal stream is not opening");
        }

        if (!reservation.sessionId().equals(opened.sessionId())) {
            throw new IllegalArgumentException("SSH session id does not match reservation");
        }

        if (timeoutNanos <= 0) {
            throw new IllegalArgumentException("Attach timeout must be positive");
        }

        this.terminalId = opened.terminalId();
        this.attachStartedNanos = nowNanos;
        this.attachTimeoutNanos = timeoutNanos;
        this.state = WAITING_ATTACH;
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

        switch (state) {
            case CLOSING -> {
                return Optional.of(closeAttempt.waiter());
            }
            case WAITING_ATTACH -> {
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

        closeAttempt = new CloseAttempt(reason);
        state = CLOSING;

        return Optional.of(closeAttempt);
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
        SHUTDOWN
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
