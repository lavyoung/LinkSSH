package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshTerminalPort;

import java.util.*;

/**
 * 管理当前进程的终端打开占位与活动通道关联，不执行网络操作。
 *
 * <p>待打开与已打开终端共同占用额度，同一父连接最多一个占位。
 * 所有索引在同一短锁内更新，通道打开、读写、关闭必须在锁外执行。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalRegistry {

    /**
     * 当前实例允许同时存在的打开中和活动终端数量。
     */
    private final int capacity;

    /**
     * 父连接索引，也是包含打开中资源的额度计数依据。
     */
    private final Map<SshSessionId, Reservation> reservations = new HashMap<>();

    /**
     * 仅登记已经成功打开并转交给应用层的通道。
     */
    private final Map<SshTerminalId, Registration> active = new HashMap<>();

    /**
     * 创建有界注册表。
     *
     * @param capacity 同时占位上限，范围为 1 至 1024
     * @throws IllegalArgumentException 当额度超出允许范围时抛出
     */
    SshTerminalRegistry(int capacity) {
        if (capacity < 1 || capacity > 1024) {
            throw new IllegalArgumentException("Terminal capacity must be between 1 and 1024");
        }

        this.capacity = capacity;
    }

    /**
     * 在网络打开前原子预留父连接和额度，不验证父连接授权。
     *
     * @param callerSessionId 上层已认证并授权的调用者身份
     * @param sessionId       上层已验证归属的父 SSH 连接
     * @return 本次独占凭据，或重复打开、不可访问、容量已满的拒绝
     * @throws NullPointerException 当任一参数为空时抛出
     */
    synchronized ReservationResult reserve(UUID callerSessionId, SshSessionId sessionId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(sessionId, "SSH session id must not be null");
        Reservation existing = reservations.get(sessionId);
        if (existing != null) {
            return new Rejected(existing.callerSessionId().equals(callerSessionId)
                ? SshTerminalManagement.OpenRejection.ALREADY_OPEN
                : SshTerminalManagement.OpenRejection.SESSION_NOT_AVAILABLE);
        }

        if (reservations.size() >= capacity) {
            return new Rejected(SshTerminalManagement.OpenRejection.CAPACITY_EXCEEDED);
        }

        SshTerminalId terminalId;
        do {
            terminalId = SshTerminalId.newId();
        } while (containsTerminalId(terminalId));

        Reservation registration = new Reservation(callerSessionId, sessionId, terminalId);
        reservations.put(sessionId, registration);
        return registration;
    }

    /**
     * 登记本次占位实际打开的通道，成功后注册表开始持有句柄。
     *
     * @param reservation reserve 返回的原对象，不接受等值复制品
     * @param channel     本次新打开、尚未登记到其他位置的通道
     * @return 是否登记成功；失败由调用方在锁外关闭通道
     * @throws NullPointerException 当任一参数为空时抛出
     */
    synchronized boolean register(Reservation reservation, SshTerminalPort.Channel channel) {
        Objects.requireNonNull(reservation, "Terminal reservation must not be null");
        Objects.requireNonNull(channel, "Terminal channel must not be null");
        if (reservations.get(reservation.sessionId()) != reservation || active.containsKey(reservation.terminalId())) {
            return false;
        }

        active.put(reservation.terminalId(), new Registration(reservation, channel));
        return true;
    }

    /**
     * 查找归属于当前调用者的活动登记，未命中和归属不符统一返回空。
     *
     * @param callerSessionId 可信调用者身份
     * @param terminalId      目标终端
     * @return 登记快照；不保证随后通道仍然存活
     * @throws NullPointerException 当任一参数为空时抛出
     */
    synchronized Optional<Registration> find(UUID callerSessionId, SshTerminalId terminalId) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(terminalId, "SSH terminal id must not be null");
        Registration registration = active.get(terminalId);
        return registration != null && registration.reservation().callerSessionId().equals(callerSessionId)
            ? Optional.of(registration)
            : Optional.empty();
    }

    /**
     * 在候选通道已回收后释放失败的打开占位，不能释放活动终端。
     *
     * @param reservation 本次 reserve 返回的原对象
     * @return 是否实际释放；迟到、重复或已经登记时为 false
     * @throws NullPointerException 当占位为空时抛出
     */
    synchronized boolean release(Reservation reservation) {
        Objects.requireNonNull(reservation, "Terminal reservation must not be null");
        if (reservations.get(reservation.sessionId()) != reservation || active.containsKey(reservation.terminalId())) {
            return false;
        }
        reservations.remove(reservation.sessionId());
        return true;
    }

    /**
     * 通道已完成关闭后移除登记和占位，不在锁内关闭资源。
     *
     * @param registration find 返回的原登记对象
     * @return 是否实际移除；旧登记不能影响后来打开的终端
     * @throws NullPointerException 当登记为空时抛出
     */
    synchronized boolean remove(Registration registration) {
        Objects.requireNonNull(registration, "Terminal registration must not be null");
        Reservation reservation = registration.reservation();
        if (active.get(reservation.terminalId()) != registration) {
            return false;
        }

        active.remove(reservation.terminalId());
        reservations.remove(reservation.sessionId(), reservation);
        return true;
    }

    /**
     * 仅在注册表锁内检查已占用标识，包含尚未完成打开的终端。
     */
    private boolean containsTerminalId(SshTerminalId terminalId) {
        return reservations.values().stream().anyMatch(reservation ->
            reservation.terminalId().equals(terminalId));
    }

    /**
     * 一次预留的互斥结果，不对外作为 HTTP 响应。
     */
    sealed interface ReservationResult permits Reservation, Rejected {
    }


    /**
     * 本次打开的独占凭据，其原对象身份参与迟到结果检查。
     *
     * @param callerSessionId 已验证的调用者身份
     * @param sessionId       父 SSH 连接
     * @param terminalId      本次分配的新终端标识
     */
    record Reservation(UUID callerSessionId, SshSessionId sessionId,
                       SshTerminalId terminalId) implements ReservationResult {
        /**
         * 校验占位的完整身份。
         *
         * @throws NullPointerException 当任一参数为空时抛出
         */
        Reservation {
            Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
            Objects.requireNonNull(sessionId, "SSH session id must not be null");
            Objects.requireNonNull(terminalId, "SSH terminal id must not be null");
        }

        @Override
        public String toString() {
            return "Reservation[redacted]";
        }
    }

    /**
     * 预留失败，不发生网络打开。
     *
     * @param reason 稳定业务拒绝原因
     */
    record Rejected(SshTerminalManagement.OpenRejection reason) implements ReservationResult {
        /**
         * 校验拒绝原因。
         *
         * @throws NullPointerException 当拒绝原因为空时抛出
         */
        Rejected {
            Objects.requireNonNull(reason, "Terminal rejection must not be null");
        }
    }

    /**
     * 活动资源登记，仅在应用层内部持有。
     *
     * @param reservation 本次打开占位
     * @param channel     应用层负责最终关闭的终端通道
     */
    record Registration(Reservation reservation, SshTerminalPort.Channel channel) {
        /**
         * 校验活动登记需要的占位与通道。
         *
         * @throws NullPointerException 当任一参数为空时抛出
         */
        Registration {
            Objects.requireNonNull(reservation, "Terminal reservation must not be null");
            Objects.requireNonNull(channel, "Terminal channel must not be null");
        }

        @Override
        public String toString() {
            return "Registration[redacted]";
        }
    }

}
