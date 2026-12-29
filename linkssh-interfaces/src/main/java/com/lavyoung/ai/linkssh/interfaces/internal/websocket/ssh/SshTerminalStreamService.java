package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenCommand;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenRejection;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenResult;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.*;
import lombok.AccessLevel;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * 协调终端流的打开、发布、数据连接归属和关闭。
 *
 * <p>注册表管理流额度和关闭执行权，流持有原始数据连接及其关闭事实，
 * Execution 持有实际 SSH 通道。用例调用、身份检查和等待均在注册表锁外执行。
 * 打开入口仅供包内使用，生命周期检查和协议映射就绪后再接入 HTTP。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class SshTerminalStreamService {

    /**
     * 进程内共享的流登记与关闭协调组件。
     */
    @NonNull
    private final SshTerminalStreamRegistry registry;

    /**
     * Execution 公开用例，负责真实终端的归属校验和通道回收。
     */
    @NonNull
    private final SshTerminalManagement terminals;

    /**
     * 服务端提供的打开策略，由同包配置装配，不从客户端请求绑定。
     *
     * @param sessions       检查调用者会话有效性，不延长会话有效期
     * @param attachTimeout  发布后等待绑定和握手的共享预算
     * @param cleanupTimeout 无法发布时的独立补偿预算
     */
    record OpenPolicy(CallerSessionValidity sessions, Duration attachTimeout, Duration cleanupTimeout) {

        OpenPolicy {
            Objects.requireNonNull(sessions, "Session validity must not be null");
            positiveNanos(attachTimeout);
            positiveNanos(cleanupTimeout);
        }

        /**
         * 在网络打开前和交付后复核可信调用者。
         *
         * @param callerSessionId 认证入口提供的会话标识
         * @throws SecurityException 会话已经失效
         */
        void requireActive(UUID callerSessionId) {
            SshTerminalStreamService.requireActive(sessions, callerSessionId);
        }
    }

    /**
     * 在可信身份仍有效时，取得唯一候选绑定。
     *
     * <p>身份检查位于注册表锁外；归属、期限与独占资格由注册表原子校验。
     * 返回绑定不代表握手已经成功。</p>
     *
     * @param callerSessionId 可信认证入口提供的会话身份
     * @param terminalId      待绑定的终端
     * @param sessions        服务端提供的身份有效性检查器
     * @return 原始候选绑定，不具备绑定资格时为空
     * @throws NullPointerException 任一参数为空
     * @throws SecurityException    身份已经失效
     * @throws RuntimeException     身份检查或登记发生技术故障，保留原始异常
     */
    Optional<SshTerminalStream.Attachment> beginAttach(UUID callerSessionId, SshTerminalId terminalId,
                                                       CallerSessionValidity sessions) {
        Objects.requireNonNull(terminalId, "Terminal id must not be null");
        requireActive(sessions, callerSessionId);
        return registry.beginAttach(callerSessionId, terminalId);
    }

    /**
     * 在握手成功后复核身份，并将原始连接交给当前流持有。
     *
     * @param attachment 原始绑定对象
     * @param connection 原始 WebSocket 连接
     * @param sessions   服务端身份有效性检查器
     * @return 本次首次激活成功时返回 true
     * @throws NullPointerException 任一参数为空
     * @throws SecurityException    身份已经失效
     * @throws RuntimeException     身份检查或登记故障
     */
    boolean completeAttach(SshTerminalStream.Attachment attachment, WebSocketSession connection,
                           CallerSessionValidity sessions) {

        Objects.requireNonNull(attachment, "Terminal attachment must not be null");
        Objects.requireNonNull(connection, "WebSocket session must not be null");
        requireActive(sessions, attachment.reservation().callerSessionId());

        if (!connection.isOpen()) {
            return false;
        }
        return registry.completeAttach(attachment, connection);
    }

    /**
     * 由 Handler 的 afterConnectionClosed 提交原始连接的关闭事实。
     *
     * <p>不执行或等待终端关闭，不要求身份仍然有效。</p>
     *
     * @param attachment 原始绑定对象
     * @param connection 发出回调的原始连接
     * @return 首次确认已持有连接关闭时返回 true
     * @throws NullPointerException 任一参数为空
     */
    boolean connectionClosed(SshTerminalStream.Attachment attachment, WebSocketSession connection) {
        return registry.connectionClosed(attachment, connection)
            .map(SshTerminalStream.Connection::markClosed)
            .orElse(false);
    }

    /**
     * 撤销失败握手持有的绑定资格，不因身份失效而阻止撤销。
     *
     * <p>此方法不关闭 SSH 终端或候选网络连接；需要关闭流时复用现有 close。
     * 已到期、已活动或已关闭的绑定不会回到等待状态。</p>
     *
     * @param attachment 握手入口持有的原始绑定对象
     * @return 本候选在原期限内成功撤销时返回 true
     * @throws NullPointerException 绑定对象为空
     */
    boolean abortAttach(SshTerminalStream.Attachment attachment) {
        return registry.abortAttach(attachment);
    }

    /**
     * 为打开与握手共用同一身份有效性规则，不续期、不吞掉检查故障。
     *
     * @param sessions        服务端提供的检查器
     * @param callerSessionId 原可信会话身份
     * @throws NullPointerException 任一参数为空
     * @throws SecurityException    身份已经失效
     * @throws RuntimeException     身份检查发生技术故障
     */
    private static void requireActive(CallerSessionValidity sessions, UUID callerSessionId) {
        Objects.requireNonNull(sessions, "Session validity must not be null");
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        if (!sessions.isActive(callerSessionId)) {
            throw new SecurityException("Caller session is inactive");
        }
    }

    /**
     * 预留流额度并打开终端，只有成功登记后才交付 Opened。
     *
     * <p>尚未取得 Opened 时，真实资源的回收归 Execution 负责。
     * 取得后若身份失效、预算耗尽或发布被停机拒绝，则使用原预留补偿清理。
     * 补偿使用独立预算，不代表整个调用具有等于打开预算的硬截止时间。</p>
     *
     * @param command 可信调用者、父连接、初始尺寸和打开等待预算
     * @param policy  服务端提供的身份检查及超时策略
     * @return 已发布终端，或沿用 Execution 契约的正常拒绝
     * @throws NullPointerException 命令、策略或 Execution 结果为空
     * @throws ArithmeticException  打开预算超出纳秒表示范围
     * @throws SecurityException    调用者会话已经失效
     * @throws InterruptedException 当前线程中断，必要收尾后恢复标记并传播
     * @throws TimeoutException     打开或补偿执行前预算耗尽
     * @throws RuntimeException     用例、身份检查、登记或补偿故障，保留原始原因
     */
    OpenResult open(OpenCommand command, OpenPolicy policy) throws InterruptedException, TimeoutException {

        Objects.requireNonNull(command, "Open command must not be null");
        Objects.requireNonNull(policy, "Open policy must not be null");
        long budget = positiveNanos(command.timeout());
        long started = System.nanoTime();
        policy.requireActive(command.callerSessionId());

        ReservationResult admission = registry.reserve(command.callerSessionId(), command.sessionId());
        if (admission instanceof Rejection rejection) {
            return switch (rejection) {
                case CAPACITY_EXCEEDED -> OpenRejection.CAPACITY_EXCEEDED;
                case STOPPING -> OpenRejection.SESSION_NOT_AVAILABLE;
            };
        }

        Reservation entry = (Reservation) admission;
        OpenResult result;
        try {
            long remaining = remainingOpen(started, budget);
            OpenCommand request = new OpenCommand(entry.callerSessionId(), entry.sessionId(), command.size(), Duration.ofNanos(remaining));
            result = Objects.requireNonNull(terminals.open(request), "Missing terminal open result");
        } catch (InterruptedException | TimeoutException | RuntimeException | Error failure) {
            restoreInterrupt(failure);
            try {
                releaseOpening(entry);
            } catch (RuntimeException | Error releaseFailure) {
                preserveFailure(failure, releaseFailure);
            }
            throw failure;
        }

        if (result instanceof OpenRejection rejection) {
            releaseOpening(entry);
            return rejection;
        }
        return publishOrCompensate(entry, (Opened) result, policy, started, budget);
    }

    /**
     * 复核交付结果，发布失败时保留执行原因并尝试必要补偿。
     *
     * @param entry   本次打开的原始预留
     * @param opened  Execution 已交付的终端
     * @param policy  服务端打开策略
     * @param started 打开操作起始时间
     * @param budget  打开总纳秒预算
     * @return 已发布终端或停机拒绝
     * @throws InterruptedException  打开或补偿被中断
     * @throws TimeoutException      对应预算耗尽
     * @throws IllegalStateException 交付结果或登记不一致
     */
    private OpenResult publishOrCompensate(Reservation entry, Opened opened, OpenPolicy policy, long started, long budget) throws InterruptedException, TimeoutException {

        if (!entry.sessionId().equals(opened.sessionId())) {
            // 不按错误父连接的交付结果执行关闭。
            releaseOpening(entry);
            throw new IllegalStateException("Unexpected terminal parent");
        }

        Publication publication;
        try {
            policy.requireActive(entry.callerSessionId());
            synchronized (registry) {
                // 等锁耗时计入打开预算，锁内只检查期限并发布登记。
                remainingOpen(started, budget);
                publication = registry.publishOpened(entry, opened, policy.attachTimeout().toNanos());
            }
        } catch (InterruptedException | TimeoutException | RuntimeException | Error failure) {
            try {
                compensate(entry, opened, policy);
            } catch (InterruptedException | TimeoutException | RuntimeException | Error cleanup) {
                preserveFailure(failure, cleanup);
            } finally {
                restoreInterrupt(failure);
            }
            throw failure;
        }

        return switch (publication) {
            case PUBLISHED -> opened;
            case STOPPING -> {
                compensate(entry, opened, policy);
                yield OpenRejection.SESSION_NOT_AVAILABLE;
            }
            case ALREADY_INDEXED -> {
                // 原有终端继续归原操作，只撤销本次未使用的预留。
                releaseOpening(entry);
                throw new IllegalStateException("Terminal already indexed");
            }
            case STALE_RESERVATION -> throw new IllegalStateException("Stale opening reservation");
        };
    }

    /**
     * 撤销没有独立资源待回收的原始打开预留。
     *
     * @param entry 本次打开持有的预留
     * @throws IllegalStateException 预留失效或已经离开打开阶段
     */
    private void releaseOpening(Reservation entry) {
        if (!registry.release(entry)) {
            throw new IllegalStateException("Opening reservation was lost");
        }
    }

    /**
     * 使用原始预留取得补偿执行权，复用正常关闭的锁外回收流程。
     *
     * @param entry  当前打开操作的原始预留
     * @param opened 本次已打开但尚未发布的终端
     * @param policy 服务端打开策略
     * @throws InterruptedException 真实清理被中断
     * @throws TimeoutException     补偿开始执行前预算已经耗尽
     */
    private void compensate(Reservation entry, Opened opened, OpenPolicy policy) throws InterruptedException, TimeoutException {

        long started = System.nanoTime();
        CloseHandle handle = registry.beginOpenCompensation(entry, opened).orElseThrow(() -> new IllegalStateException("Terminal compensation was rejected"));
        long remaining = policy.cleanupTimeout().toNanos() - (System.nanoTime() - started);
        closeOwned(handle, remaining);
    }

    /**
     * 检查当前线程取消并扣除本次打开耗时。
     *
     * <p>取出中断标记以便执行必要补偿，捕获方负责在传播前恢复标记。</p>
     *
     * @param started 打开起始时间
     * @param budget  打开总纳秒预算
     * @return 剩余的正数纳秒预算
     * @throws InterruptedException 当前线程已经被中断
     * @throws TimeoutException     打开预算已经耗尽
     */
    private static long remainingOpen(long started, long budget) throws InterruptedException, TimeoutException {

        if (Thread.interrupted()) {
            throw new InterruptedException("Terminal opening interrupted");
        }
        long remaining = budget - (System.nanoTime() - started);
        if (remaining <= 0) {
            throw new TimeoutException("Terminal open budget exhausted");
        }
        return remaining;
    }

    /**
     * 显式关闭已登记的终端及已持有的数据连接，保留父 SSH 连接。
     *
     * <p>未知、已移除、无权访问或仅供内部清理的终端均幂等返回。</p>
     *
     * @param callerSessionId 可信认证入口提供的调用者会话
     * @param terminalId      请求关闭的终端
     * @param timeout         本次关闭预算，包含取得执行权的耗时
     * @throws NullPointerException     任一参数为空
     * @throws IllegalArgumentException 预算非正
     * @throws ArithmeticException      预算超出 long 纳秒范围
     * @throws InterruptedException     当前线程被中断，恢复标记后传播
     * @throws TimeoutException         执行前预算耗尽，或本调用方等待超时
     * @throws ExecutionException       等待方观察到本轮清理失败
     * @throws RuntimeException         执行方清理失败或登记不一致
     */
    public void close(UUID callerSessionId, SshTerminalId terminalId, Duration timeout) throws InterruptedException, TimeoutException, ExecutionException {

        closeWithinBudget(timeout, () -> registry.beginClose(callerSessionId, terminalId));
    }

    /**
     * 按注册表提供的原始预留处理内部关闭请求，保留父 SSH 连接。
     *
     * <p>供超时与停机任务在各自执行线程调用。登记失效、触发条件不满足或
     * 终端尚未打开时幂等返回；真正取得执行权后复用显式关闭的收尾流程。
     * 本方法不创建异步任务，不记录或转换底层异常。</p>
     *
     * @param reservation 注册表提供的原始预留，不能使用等值复制品替代
     * @param reason      服务端确定的关闭原因，不从客户端请求绑定
     * @param timeout     本次关闭或等待预算，包含取得执行权的耗时
     * @throws NullPointerException     任一参数为空
     * @throws IllegalArgumentException 预算非正
     * @throws ArithmeticException      预算超出 long 纳秒范围
     * @throws InterruptedException     当前线程被中断，恢复标记后传播
     * @throws TimeoutException         执行前预算耗尽，或本调用方等待超时
     * @throws ExecutionException       等待方观察到本轮清理失败
     * @throws RuntimeException         执行方清理失败或登记不一致
     */
    void close(Reservation reservation, CloseReason reason, Duration timeout) throws InterruptedException, TimeoutException, ExecutionException {

        closeWithinBudget(timeout, () -> registry.beginClose(reservation, reason));
    }

    /**
     * 在同一预算内取得关闭决定，并执行清理或等待已有轮次。
     *
     * <p>显式关闭保留调用者归属检查，内部关闭保留原始预留与原因校验。
     * 两种入口只提供各自的注册表查询，共享预算、锁外收尾和中断处理。</p>
     *
     * @param timeout 本次正数等待预算
     * @param decide  在预算开始后调用一次的注册表查询
     * @throws NullPointerException     预算为空，或具体查询参数为空
     * @throws IllegalArgumentException 预算非正
     * @throws ArithmeticException      纳秒转换溢出
     * @throws InterruptedException     当前执行或等待线程被中断
     * @throws TimeoutException         执行或等待预算耗尽
     * @throws ExecutionException       其他执行方的本轮清理失败
     * @throws RuntimeException         清理或登记故障
     */
    private void closeWithinBudget(Duration timeout, Supplier<Optional<CloseHandle>> decide) throws InterruptedException, TimeoutException, ExecutionException {

        long budget = positiveNanos(timeout);
        long started = System.nanoTime();
        Optional<CloseHandle> decision = decide.get();

        if (decision.isEmpty()) {
            return;
        }

        CloseHandle handle = decision.orElseThrow();
        long remaining = budget - (System.nanoTime() - started);

        switch (handle.decision()) {
            case SshTerminalStream.CloseWaiter waiter -> {
                try {
                    waiter.await(remaining);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                }
            }
            case SshTerminalStream.CloseAttempt owner -> closeOwned(handle, remaining);
        }
    }

    /**
     * 由本轮执行方回收终端和数据连接，全部确认完成后释放登记。
     *
     * @param handle         本轮关闭句柄
     * @param remainingNanos 当前共享剩余预算
     * @throws InterruptedException 清理被中断，恢复标记后传播
     * @throws TimeoutException     预算耗尽或尚未确认连接关闭
     * @throws RuntimeException     清理失败或登记不一致
     */
    private void closeOwned(CloseHandle handle, long remainingNanos)
        throws InterruptedException, TimeoutException {

        try {
            if (remainingNanos <= 0) {
                throw new TimeoutException("Terminal close budget exhausted");
            }
            closeResources(handle, remainingNanos);
        } catch (IOException ioFailure) {
            UncheckedIOException failure =
                new UncheckedIOException("Terminal connection cleanup failed", ioFailure);
            submitFailure(handle, failure);
            throw failure;
        } catch (InterruptedException | TimeoutException | RuntimeException | Error failure) {
            restoreInterrupt(failure);
            submitFailure(handle, failure);
            throw failure;
        }

        if (!registry.completeClose(handle)) {
            throw new IllegalStateException("Terminal close result was rejected");
        }
    }

    /**
     * 在同一预算内尝试终端与数据连接回收，一方失败仍尝试另一方。
     *
     * @param handle         本轮关闭执行句柄
     * @param remainingNanos 当前共享剩余预算
     * @throws IOException          WebSocket 关闭失败
     * @throws InterruptedException 资源关闭或等待被中断
     * @throws TimeoutException     数据连接尚未确认关闭
     */
    private void closeResources(CloseHandle handle, long remainingNanos)
        throws IOException, InterruptedException, TimeoutException {

        long started = System.nanoTime();
        if (!(handle.decision() instanceof SshTerminalStream.CloseAttempt owner)) {
            throw new IllegalStateException("Terminal cleanup requires the close owner");
        }

        try {
            terminals.close(
                handle.reservation().callerSessionId(),
                handle.terminalId(),
                Duration.ofNanos(remainingNanos));
        } catch (InterruptedException | RuntimeException | Error failure) {
            try {
                closeConnection(owner, remainingNanos - (System.nanoTime() - started));
            } catch (IOException | InterruptedException | TimeoutException | RuntimeException | Error cleanup) {
                restoreInterrupt(cleanup);
                preserveFailure(failure, cleanup);
            } finally {
                restoreInterrupt(failure);
            }
            throw failure;
        }

        closeConnection(owner, remainingNanos - (System.nanoTime() - started));
    }

    /**
     * 本轮持有数据连接时，请求关闭并等待可信回调。
     *
     * @param owner          本轮关闭执行权
     * @param remainingNanos 共享剩余预算
     * @throws IOException          WebSocket 关闭失败
     * @throws InterruptedException 等待被中断
     * @throws TimeoutException     尚未确认连接关闭
     */
    private void closeConnection(SshTerminalStream.CloseAttempt owner, long remainingNanos)
        throws IOException, InterruptedException, TimeoutException {

        Optional<SshTerminalStream.Connection> connection = owner.connection();
        if (connection.isPresent()) {
            connection.orElseThrow().close(remainingNanos);
        }
    }

    /**
     * 提交本轮清理失败结果，保留登记及额度。
     *
     * <p>提交过程再次失败时保留两份诊断信息，避免形成循环异常链。</p>
     *
     * @param handle  本轮关闭执行句柄
     * @param failure 原始清理故障
     */
    private void submitFailure(CloseHandle handle, Throwable failure) {
        try {
            if (!registry.failClose(handle, failure)) {
                failure.addSuppressed(new IllegalStateException("Terminal close failure was rejected"));
            }
        } catch (RuntimeException | Error submission) {
            preserveFailure(failure, submission);
        }
    }

    /**
     * 保留原始故障与清理故障，优先传播严重错误，避免直接循环引用。
     *
     * @param failure 原始故障
     * @param extra   后续清理或登记故障
     */
    static void preserveFailure(Throwable failure, Throwable extra) {
        if (extra == failure) {
            return;
        }
        if (extra.getCause() == failure) {
            if (extra instanceof Error fatal) {
                throw fatal;
            }
            if (extra instanceof RuntimeException wrapper) {
                throw wrapper;
            }
            throw new IllegalStateException("Terminal cleanup failed", extra);
        }
        if (extra instanceof Error fatal && !(failure instanceof Error)) {
            fatal.addSuppressed(failure);
            throw fatal;
        }
        failure.addSuppressed(extra);
    }

    /**
     * 校验正数预算并转换为纳秒，打开与关闭共享此规则。
     *
     * @param timeout 待校验时长
     * @return 正数纳秒预算
     * @throws NullPointerException     时长为空
     * @throws IllegalArgumentException 时长非正
     * @throws ArithmeticException      纳秒转换溢出
     */
    private static long positiveNanos(Duration timeout) {
        long nanos = Objects.requireNonNull(timeout, "Timeout must not be null").toNanos();
        if (nanos <= 0) {
            throw new IllegalArgumentException("Timeout must be positive");
        }
        return nanos;
    }

    /**
     * 恢复当前线程因 InterruptedException 丢失的中断标记。
     *
     * @param failure 当前线程捕获的原始故障
     */
    private static void restoreInterrupt(Throwable failure) {
        if (failure instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
    }
}
