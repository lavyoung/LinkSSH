package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import lombok.AccessLevel;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.core.task.AsyncTaskExecutor;

import java.util.Objects;
import java.util.concurrent.*;

/**
 * 协调清理任务的登记、异步提交及只读结果观察。
 *
 * <p>不决定流关闭原因或修改流状态。调用方提供内部清理操作，
 * 并负责保留、观察成功提交的结果，在最终边界完成必要诊断。
 * 本组件不吞异常、不输出异常消息，也不开放任务取消能力。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class SshTerminalCleanupDispatcher {

    /**
     * 清理任务的有界登记与去重组件。
     */
    @NonNull
    private final SshTerminalCleanupTasks tasks;
    /**
     * 由装配方注入的专用清理执行器，不使用检查调度器。
     */
    @NonNull
    private final AsyncTaskExecutor executor;

    /**
     * 登记并提交一个清理操作。
     *
     * <p>重复或登记满额时不提交任务。执行器拒绝提交时撤销未开始的登记，
     * 保留并传播原始异常。清理操作抛出的异常由 Future 保留，
     * 调用方必须观察 Accepted 中的结果，不能丢弃句柄。</p>
     *
     * @param reservation 流注册表提供的原始预留
     * @param cleanup     在工作线程执行的内部清理及必要收尾
     * @return 成功提交的结果句柄，或未创建新任务的拒绝原因
     * @throws NullPointerException       任一参数为空
     * @throws RejectedExecutionException 专用执行器拒绝提交
     * @throws RuntimeException           提交发生其他技术故障
     * @throws Error                      提交发生严重故障
     */
    Submission submit(SshTerminalStreamRegistry.Reservation reservation, Callable<Void> cleanup) {
        Objects.requireNonNull(cleanup, "Cleanup operation must not be null");
        SshTerminalCleanupTasks.Admission admission = tasks.reserve(reservation);
        if (admission instanceof SshTerminalCleanupTasks.Rejection rejection) {
            return new Skipped(rejection);
        }

        SshTerminalCleanupTasks.Ticket ticket = (SshTerminalCleanupTasks.Ticket) admission;
        Future<Void> future;
        try {
            future = executor.submit(() -> run(ticket, cleanup));
        } catch (RuntimeException | Error failure) {
            if (!tasks.rejected(ticket)) {
                failure.addSuppressed(new IllegalStateException("Rejected cleanup registration could not be released"));
            }
            throw failure;
        }
        return new Accepted(new Completion(future));
    }

    /**
     * 在工作线程执行清理，并在主体结束后释放任务登记。
     *
     * @param ticket  本次提交取得的原始票据
     * @param cleanup 内部清理操作
     * @return 清理操作的完成值
     * @throws Exception 清理失败，保留原始异常供 Future 观察
     * @throws Error     清理发生严重故障，交给 Future 保留
     */
    private Void run(SshTerminalCleanupTasks.Ticket ticket, Callable<Void> cleanup) throws Exception {
        if (!tasks.start(ticket)) {
            throw new IllegalStateException("Cleanup task registration is no longer pending");
        }

        Throwable original = null;
        try {
            return cleanup.call();
        } catch (Exception | Error failure) {
            original = failure;
            throw failure;
        } finally {
            if (!tasks.finished(ticket)) {
                IllegalStateException releaseFailure = new IllegalStateException("Cleanup task registration could not be released");
                if (original == null) {
                    throw releaseFailure;
                }
                original.addSuppressed(releaseFailure);
            }
        }
    }

    /**
     * 清理提交的互斥结果。
     */
    sealed interface Submission permits Accepted, Skipped {

    }

    /**
     * 执行器已经接收任务；不表示清理已经成功。
     *
     * @param completion 调用方必须保留并观察的只读结果
     */
    record Accepted(Completion completion) implements Submission {
        Accepted {
            Objects.requireNonNull(completion, "Cleanup completion must not be null");
        }
    }

    /**
     * 本次没有创建新任务，复用任务登记组件的拒绝原因。
     *
     * @param reason 已有登记或登记容量不足
     */
    record Skipped(SshTerminalCleanupTasks.Rejection reason) implements Submission {

        Skipped {
            Objects.requireNonNull(reason, "Cleanup rejection must not be null");
        }
    }

    /**
     * 只读的任务结果句柄，不向观察方暴露可取消的 Future。
     *
     * <p>结果完成表示任务主体及其登记收尾已经结束。
     * 流清理是否成功仍须观察 await 的结果；执行器整体停机另行确认。</p>
     */
    static final class Completion {
        /**
         * 专用执行器返回的内部 Future，仅通过本句柄提供观察操作。
         */
        private final Future<Void> future;

        private Completion(Future<Void> future) {
            this.future = Objects.requireNonNull(future, "Cleanup future must not be null");
        }

        /**
         * 判断是否已有可观察结果。
         *
         * @return 成功或失败结果已经完成时返回 true
         */
        boolean isDone() {
            return future.isDone();
        }

        /**
         * 在调用方剩余预算内观察本次清理结果。
         *
         * <p>超时或中断不会取消清理；捕获中断的调用方负责恢复中断标记。
         * 读取失败不会清除原始原因，也不会自动重试清理。</p>
         *
         * @param remainingNanos 当前观察方剩余预算，非正数时只检查已有结果
         * @throws InterruptedException 当前观察线程被中断
         * @throws TimeoutException     当前观察预算耗尽
         * @throws ExecutionException   清理失败，cause 保留原始异常
         */
        void await(long remainingNanos) throws InterruptedException, TimeoutException, ExecutionException {
            future.get(remainingNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }
}
