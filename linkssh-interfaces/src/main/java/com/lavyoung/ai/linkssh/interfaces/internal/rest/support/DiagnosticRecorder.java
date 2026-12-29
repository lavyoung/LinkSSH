package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.interfaces.internal.diagnostics.SanitizedTrace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;

import java.util.Objects;
import java.util.UUID;

/**
 * 在 HTTP 最终失败边界生成 errorId 并记录一次有界脱敏诊断。
 *
 * <p>处理主机公钥探测及终端入口的已知技术异常。脱敏栈格式化复用
 * SanitizedTrace，记录时机及日志级别仍由本边界负责。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class DiagnosticRecorder {

    /**
     * 当前 HTTP 最终诊断边界使用的日志。
     */
    private static final Logger LOG =
        LoggerFactory.getLogger(DiagnosticRecorder.class);

    /**
     * 在转换结果并丢弃原始异常链前调用一次。
     *
     * @param raw       完整异常，不能提前丢弃 cause 或 suppressed
     * @param operation 代码中的固定操作名，不接收用户输入
     * @return 随机关联标识，日志故障不替代原故障
     * @throws NullPointerException 任一参数为空
     */
    String recordAndGenerateErrorId(Throwable raw, String operation) {
        Objects.requireNonNull(raw, "Diagnostic failure must not be null");
        Objects.requireNonNull(operation, "Diagnostic operation must not be null");
        String id = UUID.randomUUID().toString();
        try {
            String trace = SanitizedTrace.format(raw);
            LoggingEventBuilder event =
                raw instanceof SshHostKeyManagement.ProbeException probe
                    && probe.failure() != SshHostKeyManagement.ProbeFailure.UNEXPECTED
                    ? LOG.atWarn() : LOG.atError();
            event.log(
                "HTTP dependency failed; operation={}; errorId={}; sanitizedTrace={}",
                operation, id, trace);
        } catch (RuntimeException failure) {
            System.err.println("HTTP diagnostic unavailable; errorId=" + id);
        }
        return id;
    }
}
