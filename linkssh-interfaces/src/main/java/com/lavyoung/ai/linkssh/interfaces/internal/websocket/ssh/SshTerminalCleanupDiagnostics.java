package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.diagnostics.SanitizedTrace;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * 终端清理及生命周期的最终脱敏诊断，调用者负责记录归属。
 *
 * <p>不记录调用者身份、异常消息或终端正文；诊断不改变资源状态。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Slf4j
@Component
final class SshTerminalCleanupDiagnostics {

    /**
     * 为真实任务失败记录一次诊断，保持原有清理日志契约。
     */
    UUID recordAndGenerateErrorId(Throwable raw, Reservation reservation, CloseReason reason) {
        return record(raw, "ssh.terminal.cleanup", Objects.requireNonNull(reservation),
            Objects.requireNonNull(reason), false);
    }

    /**
     * 提交故障在触发边界诊断，原流保留待提交的清理请求。
     */
    UUID recordCheckFailure(Throwable raw, Reservation reservation, CloseReason reason) {
        return record(raw, "ssh.terminal.check", Objects.requireNonNull(reservation),
            Objects.requireNonNull(reason), true);
    }

    /**
     * 在异步传输边界记录原始故障，Future 的取消不能使原始故障丢失。
     */
    UUID recordTransferFailure(Throwable raw, Reservation reservation) {
        return record(raw, "ssh.terminal.transfer", Objects.requireNonNull(reservation),
            CloseReason.TRANSFER_TERMINATED, false);
    }

    /**
     * 全局检查或停机故障不虚构流身份。
     */
    UUID recordLifecycleFailure(Throwable raw) {
        return record(raw, "ssh.terminal.lifecycle", null, null, true);
    }

    /**
     * 报告未完成的停止事实，不把超时或中断当作清理成功。
     */
    void shutdownIncomplete(int streams, int tasks) {
        try {
            log.warn("Terminal stream shutdown incomplete; streams={}; cleanups={}", streams, tasks);
        } catch (RuntimeException failure) {
            System.err.println("Terminal stream shutdown incomplete; streams=" + streams + "; cleanups=" + tasks);
        }
    }

    private UUID record(Throwable raw, String operation, @Nullable Reservation reservation,
                        @Nullable CloseReason reason, boolean lifecycle) {
        Objects.requireNonNull(raw, "Diagnostic failure must not be null");
        UUID errorId = UUID.randomUUID();
        try {
            String trace = SanitizedTrace.format(raw);
            boolean warning = lifecycle
                ? raw instanceof RejectedExecutionException && raw.getSuppressed().length == 0
                : raw instanceof InterruptedException || raw instanceof TimeoutException;
            if (reservation == null) {
                log.atError().log("Terminal lifecycle failed; operation={}; errorId={}; sanitizedTrace={}",
                    operation, errorId, trace);
            } else {
                String template;
                if (lifecycle) {
                    template = "Terminal stream check failed; operation={}; operationId={}; reason={}; errorId={}; sanitizedTrace={}";
                } else if ("ssh.terminal.transfer".equals(operation)) {
                    template = "Terminal transfer failed; operation={}; operationId={}; reason={}; errorId={}; sanitizedTrace={}";
                } else {
                    template = "Terminal cleanup failed; operation={}; operationId={}; reason={}; errorId={}; sanitizedTrace={}";
                }
                (warning ? log.atWarn() : log.atError()).log(template,
                    operation, reservation.operationId(), reason.name(), errorId, trace);
            }
        } catch (RuntimeException failure) {
            String scope = lifecycle ? "lifecycle" : "cleanup";
            String correlation = reservation == null ? "" : "operationId=" + reservation.operationId() + "; ";
            System.err.println("Terminal " + scope + " diagnostic unavailable; " + correlation + "errorId=" + errorId);
        }
        return errorId;
    }
}
