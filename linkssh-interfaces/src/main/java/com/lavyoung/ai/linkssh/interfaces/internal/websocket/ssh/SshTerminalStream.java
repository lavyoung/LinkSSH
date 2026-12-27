package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;

import java.util.Objects;
import java.util.Optional;

import static com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamState.*;

/**
 * 管理单次终端流操作的生命周期状态。
 *
 * <p>记录打开预留、实际终端标识及数据连接绑定期限。
 * 实际 SSH 通道由 Execution 上下文持有。</p>
 *
 * <p>本对象不执行网络操作，不自行管理线程。
 * 所有状态访问与转换由所属注册表在同一把锁内协调。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStream {

    /**
     * 本次打开操作持有的原始预留。
     */
    private final SshTerminalStreamRegistry.Reservation reservation;

    /**
     * 当前终端流的生命周期状态。
     */
    private SshTerminalStreamState state = OPENING;

    /**
     * Execution 成功打开后分配的终端标识。
     * 打开完成之前尚不存在。
     */
    private SshTerminalId terminalId;

    /**
     * 进入等待绑定状态时的单调时钟读数，单位为纳秒。
     */
    private long attachStartedNanos;

    /**
     * 等待绑定与握手共同使用的时间预算，单位为纳秒。
     */
    private long attachTimeoutNanos;

    /**
     * 根据打开预留创建终端流。
     *
     * @param reservation 注册表分配的原始预留
     * @throws NullPointerException 当预留为空时抛出
     */
    SshTerminalStream(SshTerminalStreamRegistry.Reservation reservation) {
        this.reservation = Objects.requireNonNull(reservation, "Stream reservation must not be null");
    }

    /**
     * 返回本次打开持有的原始预留。
     *
     * @return 不可变的打开预留
     */
    SshTerminalStreamRegistry.Reservation reservation() {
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
     * <p>只有打开中的流可以接收结果。
     * 父 SSH 连接必须与打开预留一致，
     * 重复调用不得覆盖终端标识或重置绑定期限。</p>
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
     * <p>等待绑定与握手共享同一次时间预算。
     * 恰好到达截止时间也视为超时。</p>
     *
     * @param nowNanos 与打开登记使用同一来源的单调时钟读数
     * @return 处于待绑定或握手阶段且预算已经耗尽时返回 true
     */
    boolean isAttachExpired(long nowNanos) {
        if (state != WAITING_ATTACH && state != ATTACHING) {
            return false;
        }
        return nowNanos - attachStartedNanos >= attachTimeoutNanos;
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
