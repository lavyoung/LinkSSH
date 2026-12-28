package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 按打开操作登记清理任务，限制数量并避免重复提交。
 *
 * <p>只管理清理任务的提交与执行阶段，不判断流归属、关闭条件或资源清理结果。
 * 流状态与实际终端仍分别由流注册表和 Execution 管理。
 * 本组件不提交线程、不取消 Future，也不记录或转换异常。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalCleanupTasks {

    /**
     * 待提交与运行中的清理任务共同占用的容量。
     */
    private final int capacity;

    /**
     * 每个打开操作至多一个任务；登记跨越提交、执行和必要收尾。
     */
    private final Map<UUID, Ticket> registered = new HashMap<>();

    /**
     * 创建清理任务登记组件。
     *
     * @param capacity 装配时复用现有终端容量配置
     * @throws IllegalArgumentException 容量不是正数
     */
    SshTerminalCleanupTasks(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Cleanup task capacity must be positive");
        }
        this.capacity = capacity;
    }

    /**
     * 在向执行器提交前登记本次清理任务。
     *
     * @param reservation 流注册表提供的原始预留
     * @return 独占票据或明确拒绝原因
     * @throws NullPointerException 预留为空
     */
    synchronized Admission reserve(SshTerminalStreamRegistry.Reservation reservation) {
        Objects.requireNonNull(reservation, "Stream reservation must not be null");
        UUID operationId = reservation.operationId();
        if (registered.containsKey(operationId)) {
            return Rejection.ALREADY_REGISTERED;
        }
        if (registered.size() >= capacity) {
            return Rejection.CAPACITY_EXCEEDED;
        }
        Ticket ticket = new Ticket(reservation);
        registered.put(operationId, ticket);
        return ticket;
    }

    /**
     * 由实际工作线程标记本次清理主体开始执行。
     *
     * @param ticket 本次 reserve 返回的原始票据
     * @return 首次开始成功时返回 true，旧票据或重复开始返回 false
     * @throws NullPointerException 票据为空
     */
    synchronized boolean start(Ticket ticket) {
        if (!isCurrent(ticket) || ticket.started) {
            return false;
        }
        ticket.started = true;
        return true;
    }

    /**
     * 执行器明确拒绝提交后，撤销尚未开始的登记。
     *
     * <p>不能因为 Future 被取消或等待超时而调用本方法。
     * 若主体已经开始，提交方无权替工作线程释放登记。</p>
     *
     * @param ticket 本次提交持有的原始票据
     * @return 本次确实撤销未开始任务时返回 true
     * @throws NullPointerException 票据为空
     */
    synchronized boolean rejected(Ticket ticket) {
        return remove(ticket, false);
    }

    /**
     * 由工作线程在清理主体及必要异常处理结束后的 finally 中释放登记。
     *
     * <p>登记释放只表示该清理主体不再工作，不代表流或 SSH 通道已经回收。
     * 流清理失败时，流注册表仍保留登记与额度。</p>
     *
     * @param ticket 本次工作线程持有的原始票据
     * @return 本次确实释放运行中任务的登记时返回 true
     * @throws NullPointerException 票据为空
     */
    synchronized boolean finished(Ticket ticket) {
        return remove(ticket, true);
    }


    /**
     * 返回待提交及尚未完成主体收尾的任务数。
     *
     * @return 当前任务登记数量
     */
    synchronized int size() {
        return registered.size();
    }

    /**
     * 在锁内核验原始票据，防止迟到回调影响后续任务。
     *
     * @param ticket 待核验的票据
     * @return 当前登记仍持有该对象时返回 true
     * @throws NullPointerException 票据为空
     */
    private boolean isCurrent(Ticket ticket) {
        Objects.requireNonNull(ticket, "Cleanup task ticket must not be null");
        return registered.get(ticket.reservation.operationId()) == ticket;
    }

    /**
     * 在锁内按预期执行阶段释放登记。
     *
     * @param ticket  原始票据
     * @param started 是否要求主体已经开始
     * @return 原始票据及执行阶段均匹配时返回 true
     * @throws NullPointerException 票据为空
     */
    private boolean remove(Ticket ticket, boolean started) {
        if (!isCurrent(ticket) || ticket.started != started) {
            return false;
        }
        registered.remove(ticket.reservation.operationId());
        return true;
    }

    /**
     * 清理任务登记的互斥结果。
     */
    sealed interface Admission permits Ticket, Rejection {

    }

    /**
     * 尚未创建新任务的正常拒绝原因。
     */
    enum Rejection implements Admission {

        /**
         * 该打开操作已有待提交或执行中的清理任务。
         */
        ALREADY_REGISTERED,

        /**
         * 清理任务登记已满，未向执行器提交新任务。
         */
        CAPACITY_EXCEEDED
    }

    /**
     * 单次清理任务的独占票据；执行阶段只在登记组件锁内访问。
     */
    static final class Ticket implements Admission {
        /**
         * 本次清理对应的原始流预留。
         */
        private final SshTerminalStreamRegistry.Reservation reservation;

        /**
         * 清理主体是否已经开始，不能从 Future 状态推断。
         */
        private boolean started;

        private Ticket(SshTerminalStreamRegistry.Reservation reservation) {
            this.reservation = reservation;
        }

        /**
         * 取得本次清理使用的原始流预留。
         *
         * @return reserve 接收的原始预留
         */
        SshTerminalStreamRegistry.Reservation reservation() {
            return reservation;
        }

        @Override
        public String toString() {
            return "TerminalCleanupTicket[redacted]";
        }
    }
}
