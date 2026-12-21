package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.UUID;

/**
 * HTTP 最终失败边界的有界脱敏诊断，不读取异常 message，不向日志传入 Throwable。
 * 本轮只用于尚未记录诊断的公钥探测失败，不代替其他模块的日志迁移。
 */
final class DiagnosticRecorder {
    private static final Logger LOG = LoggerFactory.getLogger(DiagnosticRecorder.class);
    private static final int LIMIT = 8 * 1024;
    private static final String TRUNCATED = "[trace truncated]";

    /**
     * 在丢弃原始异常链前调用一次。
     *
     * @param raw       完整异常
     * @param operation 代码中的固定操作名
     * @return 随机关联标识，日志故障不替代原故障
     */
    String recordAndGenerateErrorId(Throwable raw, String operation) {
        Objects.requireNonNull(raw);
        Objects.requireNonNull(operation);
        String id = UUID.randomUUID().toString();
        try {
            StringBuilder trace = new StringBuilder();
            append(raw, trace, new IdentityHashMap<>(), 0, "exception");
            var event = raw instanceof SshHostKeyManagement.ProbeException probe
                && probe.failure() != SshHostKeyManagement.ProbeFailure.UNEXPECTED ? LOG.atWarn() : LOG.atError();
            event.log("HTTP dependency failed; operation={}; errorId={}; sanitizedTrace={}", operation, id, bounded(trace.toString()));
        } catch (RuntimeException failure) {
            System.err.println("HTTP diagnostic unavailable; errorId=" + id);
        }
        return id;
    }

    private static void append(Throwable raw, StringBuilder out, IdentityHashMap<Throwable, Boolean> seen,
                               int depth, String relation) {
        if (raw == null) return;
        if (depth >= 3 || out.length() >= LIMIT) {
            out.append(TRUNCATED);
            return;
        }
        if (seen.put(raw, Boolean.TRUE) != null) {
            out.append("[cycle]\n");
            return;
        }
        out.append(relation).append(": ").append(raw.getClass().getName()).append('\n');
        var frames = raw.getStackTrace();
        for (int i = 0; i < Math.min(frames.length, 20) && out.length() < LIMIT; i++) {
            String frame = frames[i].toString();
            out.append("  at ").append(frame, 0, Math.min(frame.length(), 512)).append('\n');
        }
        if (frames.length > 20) out.append(TRUNCATED).append('\n');
        append(raw.getCause(), out, seen, depth + 1, "cause");
        var suppressed = raw.getSuppressed();
        for (int i = 0; i < Math.min(suppressed.length, 2); i++)
            append(suppressed[i], out, seen, depth + 1, "suppressed");
        if (suppressed.length > 2) out.append(TRUNCATED).append('\n');
    }

    private static String bounded(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length <= LIMIT) return text;
        int budget = LIMIT - TRUNCATED.length();
        int end = 0, bytes = 0;
        while (end < text.length()) {
            int point = text.codePointAt(end);
            int size = point <= 0x7f ? 1 : point <= 0x7ff ? 2 : point <= 0xffff ? 3 : 4;
            if (bytes + size > budget) break;
            bytes += size;
            end += Character.charCount(point);
        }
        return text.substring(0, end) + TRUNCATED;
    }
}
