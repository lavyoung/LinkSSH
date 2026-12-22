package com.lavyoung.ai.linkssh.execution;

import java.util.Arrays;
import java.util.Objects;

/**
 * 持有一块有界、可清理的终端原始字节，可用于输入或输出。
 *
 * <p>保留原始字节，不解析字符、控制序列或命令。数据块可能包含敏感内容，
 * 不得用于日志、审计正文、Prompt 或自动 JSON 序列化。</p>
 *
 * <p>创建时复制有效区间，调用者负责清理源数组。使用方负责关闭本对象，
 * 接收副本的一方负责清理目标数组；关闭不能清除其他组件已经复制的数据。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class SshTerminalData implements AutoCloseable {

    /**
     * 单块最多 16 KiB，不表示整个终端的缓存或吞吐上限。
     */
    public static final int MAX_BYTES = 16 * 1024;

    /**
     * 当前对象独占的字节副本；null 表示已清理并关闭。
     */
    private byte[] data;

    /**
     * 接收工厂已经复制并校验的专属数组，不暴露给调用方。
     *
     * @param ownedData 本对象负责清理的数组
     */
    private SshTerminalData(byte[] ownedData) {
        this.data = ownedData;
    }

    /**
     * 复制源数组的一段有效数据，不保存缓冲区中未使用的尾部。
     *
     * <p>调用期间不得并发修改源区间。空块不表示 EOF 或暂时无输出，
     * 这些状态由后续读取结果单独表达。</p>
     *
     * @param source 调用者持有且负责清理的源数组
     * @param offset 有效字节在源数组中的起点
     * @param length 有效字节数，范围为 1 至 {@value #MAX_BYTES}
     * @return 持有独立副本的新数据块
     * @throws NullPointerException      当源数组为空引用时抛出
     * @throws IllegalArgumentException  当长度不在允许范围时抛出
     * @throws IndexOutOfBoundsException 当源区间超出数组边界时抛出
     */
    public static SshTerminalData copyOf(byte[] source, int offset, int length) {
        Objects.requireNonNull(source, "Terminal data source must not be null");

        if (length < 1 || length > MAX_BYTES) {
            throw new IllegalArgumentException("Terminal data length is outside the allowed range");
        }

        Objects.checkFromIndexSize(offset, length, source.length);

        return new SshTerminalData(Arrays.copyOfRange(source, offset, offset + length));
    }

    /**
     * 返回当前数据块的有效字节数。
     *
     * @return 字节数，不是字符数
     * @throws IllegalStateException 当数据块已经关闭时抛出
     */
    public synchronized int size() {
        ensureOpen();
        return data.length;
    }

    /**
     * 将整块数据复制到调用方提供的缓冲区，不返回内部数组。
     *
     * <p>目标空间不足时不写入部分数据。复制操作与 close 互斥；返回后目标
     * 副本由调用方管理，不能依赖关闭本对象清理该副本。</p>
     *
     * @param target 调用者独占使用且负责清理的目标数组
     * @param offset 写入目标数组的起点
     * @return 实际复制的字节数
     * @throws IllegalStateException     当数据块已经关闭时抛出
     * @throws NullPointerException      当目标数组为空引用时抛出
     * @throws IndexOutOfBoundsException 当目标区间容纳不下整块数据时抛出
     */
    public synchronized int copyTo(byte[] target, int offset) {
        ensureOpen();
        Objects.requireNonNull(target, "Terminal data target must not be null");
        Objects.checkFromIndexSize(offset, data.length, target.length);
        System.arraycopy(data, 0, target, offset, data.length);
        return data.length;
    }

    @Override
    public synchronized void close() {
        if (data != null) {
            Arrays.fill(data, (byte) 0);
            data = null;
        }
    }

    /**
     * 返回不含字节正文的固定说明。
     *
     * @return 脱敏后的类型描述
     */
    @Override
    public String toString() {
        return "SshTerminalData[redacted]";
    }

    /**
     * 已关闭的数据块不允许继续读取或复制。
     */
    private void ensureOpen() {
        if (data == null) {
            throw new IllegalStateException("Terminal data has already been closed");
        }
    }
}
