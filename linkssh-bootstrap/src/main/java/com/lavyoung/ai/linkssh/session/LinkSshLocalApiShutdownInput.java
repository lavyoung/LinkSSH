package com.lavyoung.ai.linkssh.session;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * 从受控父进程管道等待本地后端关闭指令。
 *
 * <p>仅在启动初始化帧已经读取完成后使用。
 * 不创建线程、不关闭输入流，也不直接关闭 Spring 上下文。</p>
 *
 * @since 0.1.0
 */
public final class LinkSshLocalApiShutdownInput {

    /**
     * 四字节 ASCII 标识 LSSD，按大端序读取。
     */
    private static final int MAGIC = 0x4C535344;

    /**
     * 当前关闭协议版本。
     */
    private static final byte VERSION = 1;

    /**
     * 四字节标识加一字节版本。
     */
    private static final int FRAME_LENGTH = 5;

    private LinkSshLocalApiShutdownInput() {
    }

    /**
     * 表示当前后端应当关闭的原因。
     */
    public enum Reason {

        /**
         * 父进程发送了完整、合法的关闭指令。
         */
        REQUESTED,

        /**
         * 读取新帧前管道已结束，父进程不再持有连接。
         */
        PARENT_DISCONNECTED
    }

    /**
     * 等待一个关闭指令或父进程管道结束。
     *
     * <p>合法帧和帧开始前的 EOF 都表示应关闭后端。
     * 部分帧、未知标识或未知版本属于协议故障，交由调用方
     * 记录诊断并执行失败关闭，不跳过字节继续猜测。</p>
     *
     * <p>本方法可能阻塞，应由专用生命周期线程调用。
     * 输入流由调用方管理，本方法不会关闭它。</p>
     *
     * @param input 已完成启动初始化读取的受控输入管道
     * @return 正常关闭请求或父进程断开的原因
     * @throws NullPointerException 当输入流为空时抛出
     * @throws EOFException         当关闭帧被截断时抛出
     * @throws IOException          当协议无效或输入读取失败时抛出
     */
    public static Reason awaitShutdown(InputStream input) throws IOException {
        Objects.requireNonNull(input, "Shutdown input must not be null");

        byte[] frame = input.readNBytes(FRAME_LENGTH);
        if (frame.length == 0) {
            return Reason.PARENT_DISCONNECTED;
        }
        if (frame.length != FRAME_LENGTH) {
            throw new EOFException("Local API shutdown frame is truncated");
        }
        ByteBuffer buffer = ByteBuffer.wrap(frame);
        if (buffer.getInt() != MAGIC) {
            throw new IOException("Invalid local API shutdown frame");
        }

        if (buffer.get() != VERSION) {
            throw new IOException("Unsupported local API shutdown version");
        }
        return Reason.REQUESTED;
    }
}
