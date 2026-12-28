package com.lavyoung.ai.linkssh.interfaces.internal.diagnostics;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.Objects;

/**
 * 为 Interfaces 的最终诊断边界生成有界脱敏异常栈。
 *
 * <p>保留异常类型、栈帧及 cause/suppressed 关系，不读取异常消息，
 * 不向日志传递 Throwable。本类型无共享可变状态，不记录日志、
 * 不生成 errorId，也不决定是否应当记录某个故障。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
public final class SanitizedTrace {

    /**
     * 最终诊断文本的 UTF-8 字节上限，同时限制构建过程的字符数量。
     */
    private static final int MAX_TRACE_BYTES = 8 * 1024;

    /**
     * 每个异常最多保留的栈帧数量。
     */
    private static final int MAX_FRAMES = 20;

    /**
     * 包含根异常在内，异常关系最多展开的层数。
     */
    private static final int MAX_RELATION_DEPTH = 3;

    /**
     * 每个异常最多展开的 suppressed 数量。
     */
    private static final int MAX_SUPPRESSED = 2;

    /**
     * 单个栈帧最多保留的字符数量，限制中间文本大小。
     */
    private static final int MAX_FRAME_CHARS = 512;

    /**
     * 截断标记只使用 ASCII，字符数等于 UTF-8 字节数。
     */
    private static final String TRUNCATED = "[trace truncated]";

    private SanitizedTrace() {
    }

    /**
     * 格式化一份独立诊断文本，不修改原始异常链。
     *
     * @param raw 最终诊断边界持有的原始异常
     * @return 不包含异常消息且不超过 8 KiB 的 UTF-8 诊断文本
     * @throws NullPointerException 原始异常为空
     */
    public static String format(Throwable raw) {
        Objects.requireNonNull(raw, "Diagnostic failure must not be null");
        StringBuilder trace = new StringBuilder();
        append(raw, trace, new IdentityHashMap<>(), 0, "exception");
        return bounded(trace.toString());
    }

    /**
     * 递归追加有限层数的异常关系，用对象身份识别循环引用。
     *
     * @param raw      当前异常，没有对应异常时为空
     * @param out      本次调用独占的文本缓冲
     * @param seen     本次调用已经展开的异常对象
     * @param depth    当前关系层数，根异常为零
     * @param relation 由内部代码指定的异常关系名称
     */
    private static void append(@Nullable Throwable raw, StringBuilder out,
                               IdentityHashMap<Throwable, Boolean> seen,
                               int depth, String relation) {
        if (raw == null) {
            return;
        }
        if (depth >= MAX_RELATION_DEPTH || out.length() >= MAX_TRACE_BYTES) {
            out.append(TRUNCATED);
            return;
        }
        if (seen.put(raw, Boolean.TRUE) != null) {
            out.append("[cycle]\n");
            return;
        }

        out.append(relation).append(": ").append(raw.getClass().getName()).append('\n');
        StackTraceElement[] frames = raw.getStackTrace();
        for (int index = 0; index < Math.min(frames.length, MAX_FRAMES)
            && out.length() < MAX_TRACE_BYTES; index++) {
            String frame = frames[index].toString();
            out.append("  at ").append(frame, 0, Math.min(frame.length(), MAX_FRAME_CHARS))
                .append('\n');
        }
        if (frames.length > MAX_FRAMES) {
            out.append(TRUNCATED).append('\n');
        }

        append(raw.getCause(), out, seen, depth + 1, "cause");
        Throwable[] suppressed = raw.getSuppressed();
        for (int index = 0; index < Math.min(suppressed.length, MAX_SUPPRESSED); index++) {
            append(suppressed[index], out, seen, depth + 1, "suppressed");
        }
        if (suppressed.length > MAX_SUPPRESSED) {
            out.append(TRUNCATED).append('\n');
        }
    }

    /**
     * 按 UTF-8 字节预算截断文本，保留完整 Unicode 码点及截断标记。
     *
     * @param text 已移除异常消息的诊断文本
     * @return 不超过字节上限的文本
     */
    private static String bounded(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length <= MAX_TRACE_BYTES) {
            return text;
        }

        int budget = MAX_TRACE_BYTES - TRUNCATED.length();
        int end = 0;
        int bytes = 0;
        while (end < text.length()) {
            int point = text.codePointAt(end);
            int size = point <= 0x7f ? 1 : point <= 0x7ff ? 2 : point <= 0xffff ? 3 : 4;
            if (bytes + size > budget) {
                break;
            }
            bytes += size;
            end += Character.charCount(point);
        }
        return text.substring(0, end) + TRUNCATED;
    }
}
