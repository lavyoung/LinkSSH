package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Accepted;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Completion;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Skipped;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Submission;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupResults.Entry;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import lombok.AccessLevel;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

import java.io.Serial;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * 统一清理结果预留、任务提交及结果句柄交接。
 *
 * <p>先取得结果位置，再经现有调度组件提交。只有明确没有接收新任务时，
 * 才撤销结果位置；成功接收后由结果组件持有唯一观察对象。
 * 本组件不等待、不取消、不重试清理，也不释放流或 SSH 资源额度。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class SshTerminalCleanupSubmission {

    /**
     * 共享的有界结果登记，必须先于任务提交取得位置。
     */
    @NonNull
    private final SshTerminalCleanupResults results;

    /**
     * 共享的清理调度组件，复用任务去重和专用执行器。
     */
    @NonNull
    private final SshTerminalCleanupDispatcher dispatcher;

    /**
     * 提交一个清理操作，并将已接收结果交给共享结果组件。
     *
     * <p>返回 true 仅表示已接收并完成结果交接，不表示清理成功。
     * 严重故障不按普通提交拒绝撤销位置，避免错误地重新提交。</p>
     *
     * @param reservation 注册表提供的原始流预留
     * @param reason      本次服务端关闭原因
     * @param cleanup     在专用工作线程执行的内部清理操作
     * @return 已接收且完成结果交接时为 true；重复或容量不足时为 false
     * @throws NullPointerException 任一参数为空
     * @throws HandoffFailure       已接收任务，但结果交接失败，异常保留只读句柄
     * @throws RuntimeException     提交或未接收位置撤销失败，原始原因继续传播
     * @throws Error                严重故障，不将其当作普通提交拒绝
     */
    boolean submit(Reservation reservation, CloseReason reason, Callable<Void> cleanup) {
        Objects.requireNonNull(cleanup, "Cleanup operation must not be null");
        Optional<Entry> reserved = results.reserve(reservation, reason);
        if (reserved.isEmpty()) {
            return false;
        }
        Entry entry = reserved.orElseThrow();

        Submission submission;
        try {
            submission = dispatcher.submit(reservation, cleanup);
        } catch (RuntimeException failure) {
            try {
                releaseUnaccepted(entry);
            } catch (RuntimeException | Error releaseFailure) {
                failure.addSuppressed(releaseFailure);
            }
            throw failure;
        }

        if (submission instanceof Skipped) {
            releaseUnaccepted(entry);
            return false;
        }

        Completion completion = ((Accepted) submission).completion();
        boolean attached;
        try {
            attached = results.attach(entry, completion);
        } catch (RuntimeException failure) {
            throw new HandoffFailure(entry, completion, failure);
        } catch (Error failure) {
            failure.addSuppressed(new HandoffFailure(entry, completion, null));
            throw failure;
        }
        if (!attached) {
            throw new HandoffFailure(entry, completion, null);
        }
        return true;
    }

    /**
     * 撤销明确没有接收任务的位置，位置失效视为内部契约错误。
     *
     * @param entry 本次提交持有的原始位置
     * @throws IllegalStateException 原始位置无法撤销
     */
    private void releaseUnaccepted(Entry entry) {
        if (!results.rejected(entry)) {
            throw new IllegalStateException("Unaccepted cleanup result entry could not be released");
        }
    }

    /**
     * 保留已接收任务的原始位置和只读结果，供最终所有者处理交接故障。
     *
     * <p>发生此异常后不得按“未接收”撤销位置、取消任务或自动重试。
     * 异常消息不包含流身份或底层异常消息。</p>
     */
    static final class HandoffFailure extends IllegalStateException {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * 本次提交取得的原始位置，不能用新位置替代。
         */
        private final Entry entry;

        /**
         * 已接收任务的只读结果，仍须由所有者保留并观察。
         */
        private final Completion completion;

        private HandoffFailure(Entry entry, Completion completion, @Nullable Throwable cause) {
            super("Accepted cleanup result could not be registered", cause);
            this.entry = Objects.requireNonNull(entry, "Cleanup result entry must not be null");
            this.completion = Objects.requireNonNull(completion, "Cleanup completion must not be null");
        }

        /**
         * @return 本次提交对应的原始结果位置
         */
        Entry entry() {
            return entry;
        }

        /**
         * @return 已接收任务的只读结果句柄
         */
        Completion completion() {
            return completion;
        }
    }
}
