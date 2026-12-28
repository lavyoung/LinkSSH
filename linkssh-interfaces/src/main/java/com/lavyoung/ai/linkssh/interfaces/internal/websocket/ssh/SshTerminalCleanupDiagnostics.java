package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.diagnostics.SanitizedTrace;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

/**
 * 在终端清理的最终失败边界记录关联诊断。
 *
 * <p>仅用于已经确认失败的清理结果。正常关闭、用户取消事实及仍在等待中的
 * 清理不调用本入口。调用方负责同一故障只记录一次，并在此之前保留原始异常链。
 * 脱敏栈复用 SanitizedTrace，不记录调用者身份或终端输入输出。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Component
final class SshTerminalCleanupDiagnostics {

    /**
     * 终端清理最终处理边界使用的日志。
     */
    private static final Logger LOG =
        LoggerFactory.getLogger(SshTerminalCleanupDiagnostics.class);

    /**
     * 由服务端固定的操作名，不接收客户端输入。
     */
    private static final String OPERATION = "ssh.terminal.cleanup";

    /**
     * 在最终处理清理失败、即将丢弃原始异常链前记录一次诊断。
     *
     * <p>清理本身超时或中断使用 WARN，其他技术故障使用 ERROR。
     * 日志故障只输出受控关联信息，不替代调用方持有的原始清理故障。</p>
     *
     * @param raw         结果观察方取得的原始清理异常，保留 cause 与 suppressed
     * @param reservation 对应操作的原始流预留
     * @param reason      由服务端确定的关闭原因
     * @return 已用于本次诊断的 UUID，供后续故障关联
     * @throws NullPointerException 任一参数为空
     */
    UUID recordAndGenerateErrorId(
        Throwable raw, Reservation reservation, CloseReason reason) {

        Objects.requireNonNull(raw, "Cleanup failure must not be null");
        Objects.requireNonNull(reservation, "Stream reservation must not be null");
        Objects.requireNonNull(reason, "Cleanup reason must not be null");

        UUID errorId = UUID.randomUUID();
        try {
            String trace = SanitizedTrace.format(raw);
            LoggingEventBuilder event =
                raw instanceof InterruptedException || raw instanceof TimeoutException
                    ? LOG.atWarn() : LOG.atError();

            event.log(
                "Terminal cleanup failed; operation={}; operationId={}; reason={}; errorId={}; sanitizedTrace={}",
                OPERATION, reservation.operationId(), reason.name(), errorId, trace);
        } catch (RuntimeException failure) {
            System.err.println(
                "Terminal cleanup diagnostic unavailable; operationId="
                    + reservation.operationId() + "; errorId=" + errorId);
        }
        return errorId;
    }
}
