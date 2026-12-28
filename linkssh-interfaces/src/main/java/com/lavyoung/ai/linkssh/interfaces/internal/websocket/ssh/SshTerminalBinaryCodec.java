package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;

/**
 * 按终端协议 v1 编解码完整二进制消息。
 *
 * <p>校验消息格式、方向和数值范围。输入顺序、输出确认、身份和连接代次
 * 由流服务检查。所有方法均不记录终端正文。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalBinaryCodec {

    /**
     * 协议版本，线格式中占一个字节。
     */
    static final int VERSION = 1;
    /**
     * 固定消息头的字节数。
     */
    static final int HEADER_BYTES = 12;
    /**
     * 完整消息上限，包含头部和正文。
     */
    static final int MAX_MESSAGE_BYTES = HEADER_BYTES + SshTerminalData.MAX_BYTES;

    /**
     * 无依赖的编解码组件不需要创建实例。
     */
    private SshTerminalBinaryCodec() {
    }

    /**
     * 从当前有效区间读取一个完整消息，不改变源缓冲区的位置和字节序。
     *
     * <p>调用方保证完整消息已经组装，并在调用期间独占源缓冲区。
     * 源缓冲区仍归调用方负责清理；返回的正文是独立副本，使用后须关闭。</p>
     *
     * @param message      完整二进制消息的有效区间
     * @param expectedKind 本接收方向允许的消息类型
     * @return 独占正文副本的帧，调用方负责关闭
     * @throws NullPointerException     任一参数为空
     * @throws IllegalArgumentException 消息头、长度、位置或方向非法
     */
    static Frame decode(ByteBuffer message, Kind expectedKind) {
        Objects.requireNonNull(message, "Binary message must not be null");
        Objects.requireNonNull(expectedKind, "Expected kind must not be null");

        int messageBytes = message.remaining();
        if (messageBytes <= HEADER_BYTES || messageBytes > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("Invalid terminal binary message length");
        }

        ByteBuffer source = message.asReadOnlyBuffer().order(ByteOrder.BIG_ENDIAN);
        int version = Byte.toUnsignedInt(source.get());
        int type = Byte.toUnsignedInt(source.get());
        short reserved = source.getShort();

        if (version != VERSION || type != expectedKind.code || reserved != 0) {
            throw new IllegalArgumentException("Invalid terminal binary message header");
        }

        long position = source.getLong();
        int bodyBytes = source.remaining();
        validate(expectedKind, position, bodyBytes);

        byte[] temporary = new byte[bodyBytes];
        try {
            source.get(temporary);
            SshTerminalData data = SshTerminalData.copyOf(temporary, 0, bodyBytes);
            return new Frame(expectedKind, position, data);
        } finally {
            Arrays.fill(temporary, (byte) 0);
        }
    }

    /**
     * 输入序号从一开始，输出位置从零开始，输出末位置不得溢出。
     *
     * @param kind      消息类型
     * @param position  输入序号或输出起始字节位置
     * @param bodyBytes 正文长度
     */
    private static void validate(Kind kind, long position, int bodyBytes) {
        Objects.requireNonNull(kind, "Binary kind must not be null");

        if (bodyBytes < 1 || bodyBytes > SshTerminalData.MAX_BYTES) {
            throw new IllegalArgumentException("Invalid terminal binary body length");
        }

        if (position < 0 || (kind == Kind.INPUT && position == 0)) {
            throw new IllegalArgumentException("Invalid terminal binary position");
        }

        if (kind == Kind.OUTPUT && position > Long.MAX_VALUE - bodyBytes) {
            throw new IllegalArgumentException("Terminal output position would overflow");
        }
    }

    /**
     * 借用正文生成完整消息，不关闭传入的数据块。
     *
     * <p>返回数组归调用方，网络发送实际结束后负责清零。
     * 调用期间不能并发关闭或修改传入的数据块。</p>
     *
     * @param kind     消息方向类型
     * @param position 输入序号或输出字节位置
     * @param data     当前调用借用的原始正文
     * @return 包含头部和正文的独立消息数组
     * @throws NullPointerException     类型或正文为空
     * @throws IllegalArgumentException 长度或位置非法
     * @throws IllegalStateException    正文已经关闭
     */
    static byte[] encode(Kind kind, long position, SshTerminalData data) {
        Objects.requireNonNull(data, "Terminal data must not be null");
        int bodyBytes = data.size();
        validate(kind, position, bodyBytes);

        byte[] message = new byte[HEADER_BYTES + bodyBytes];
        try {
            ByteBuffer header = ByteBuffer.wrap(message).order(ByteOrder.BIG_ENDIAN);
            header.put((byte) VERSION);
            header.put((byte) kind.code);
            header.putShort((short) 0);
            header.putLong(position);
            data.copyTo(message, HEADER_BYTES);
            return message;
        } catch (RuntimeException | Error failure) {
            Arrays.fill(message, (byte) 0);
            throw failure;
        }
    }

    /**
     * 消息方向类型，编码值由协议固定，不依赖枚举 ordinal。
     */
    @AllArgsConstructor
    @Getter
    enum Kind {
        /**
         * 客户端提交到服务端的终端原始输入。
         */
        INPUT(0x01),

        /**
         * 服务端发送给客户端的终端原始输出。
         */
        OUTPUT(0x02);

        /**
         * 写入头部 type 字节的协议值。
         */
        private final int code;
    }

    /**
     * 持有已解码正文的消息帧，成功构造后由本对象负责关闭正文。
     *
     * @param kind     已校验的方向
     * @param position 输入序号或输出起始字节位置
     * @param data     独占的数据块，不得用于普通日志或自动序列化
     */
    record Frame(Kind kind, long position, SshTerminalData data) implements AutoCloseable {
        Frame {
            Objects.requireNonNull(data, "Frame data must not be null");
            validate(kind, position, data.size());
        }

        @Override
        public void close() {
            data.close();
        }

        @Override
        public String toString() {
            return "SshTerminalBinaryFrame[redacted]";
        }

    }
}
