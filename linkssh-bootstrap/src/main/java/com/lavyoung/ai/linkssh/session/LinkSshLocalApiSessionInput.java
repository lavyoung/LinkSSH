package com.lavyoung.ai.linkssh.session;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 从受控启动通道读取本地 API 会话初始化帧。
 *
 * <p>只读取一帧，不等待流结束，不关闭调用方的输入流。
 * 临时令牌数组在成功或失败后均清理。</p>
 *
 * <p>有界读取只限制调用方等待时间。底层流不一定响应中断，
 * 流的最终关闭和启动失败退出由生命周期所有者负责。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class LinkSshLocalApiSessionInput {

    /**
     * 四字节 ASCII 标识 LSAS，使用大端序读取。
     */
    private static final int MAGIC = 0x4C534153;

    /**
     * 当前支持的初始化帧版本。
     */
    private static final int VERSION = 1;

    /**
     * 当前协议要求的随机令牌长度。
     */
    private static final int TOKEN_LENGTH = 32;

    /**
     * 启动阶段允许的最长令牌等待时间。
     */
    private static final Duration MAX_READ_TIMEOUT = Duration.ofSeconds(10);

    private LinkSshLocalApiSessionInput() {
    }

    /**
     * 在指定时间内读取初始化帧。
     *
     * <p>成功返回后，会话关闭责任交给调用方。
     * 超时或中断时，已创建但未交付的会话以及迟到会话均会关闭。</p>
     *
     * <p>只供受控启动流程调用，不用于处理 HTTP 请求。
     * 调用失败后，启动流程必须关闭输入通道并终止启动。</p>
     *
     * @param input       受控启动通道，由调用方管理生命周期
     * @param lifetime    本地会话有效期，最长三十分钟
     * @param clock       服务端时钟
     * @param readTimeout 正数等待时间，最长十秒
     * @return 已初始化的本地会话
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当等待时间或有效期非法时抛出
     * @throws SocketTimeoutException   当等待超时而放弃结果时抛出
     * @throws IOException              当帧格式或输入流读取失败时抛出
     * @throws InterruptedException     当调用方等待被中断时传播
     */
    public static LinkSshLocalApiSession readWithin(InputStream input, Duration lifetime, Clock clock, Duration readTimeout) throws IOException, InterruptedException {
        Objects.requireNonNull(input, "Session input must not be null");
        Objects.requireNonNull(lifetime, "Session lifetime must not be null");
        Objects.requireNonNull(clock, "Clock must not be null");
        Objects.requireNonNull(readTimeout, "Read timeout must not be null");

        if (readTimeout.isZero() || readTimeout.isNegative() || readTimeout.compareTo(MAX_READ_TIMEOUT) > 0) {
            throw new IllegalArgumentException("Read timeout must be positive and at most ten seconds");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Local API session input was interrupted");
        }

        CompletableFuture<LinkSshLocalApiSession> result = new CompletableFuture<>();
        Thread reader = Thread.ofVirtual().name("linkssh-local-api-session-input").start(() -> {
            try {
                LinkSshLocalApiSession session = read(input, lifetime, clock);
                if (!result.complete(session)) {
                    session.close();
                }
            } catch (IOException | RuntimeException | Error failure) {
                result.completeExceptionally(failure);
            }
        });

        boolean delivered = false;
        try {
            LinkSshLocalApiSession session = result.get(readTimeout.toNanos(), TimeUnit.NANOSECONDS);
            delivered = true;
            return session;
        } catch (TimeoutException failure) {
            SocketTimeoutException timeout = new SocketTimeoutException("Local API session input timed out");
            timeout.initCause(failure);
            throw timeout;
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof IOException ioFailure) {
                throw ioFailure;
            }
            if (cause instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            if (cause instanceof Error fatal) {
                throw fatal;
            }
            throw new IOException("Local API session input failed", cause);
        } finally {
            if (!delivered) {
                result.whenComplete((session, failure) -> {
                    if (session != null) {
                        session.close();
                    }
                });
                result.cancel(false);
                reader.interrupt();
            }
        }
    }

    /**
     * 读取并校验一帧初始化数据，创建本地 API 会话。
     *
     * <p>本方法本身不限制等待时间。实际启动流程使用 readWithin。
     * 会话只保留摘要，临时令牌数组始终由本方法清理。</p>
     *
     * @param input    受控启动通道，由调用方管理生命周期
     * @param lifetime 本地会话有效期，最长三十分钟
     * @param clock    服务端时钟
     * @return 已初始化的本地会话，关闭责任转交调用方
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当会话有效期不合法时抛出
     * @throws EOFException             当初始化帧被截断时抛出
     * @throws IOException              当标识、版本不支持或流读取失败时抛出
     */
    public static LinkSshLocalApiSession read(InputStream input, Duration lifetime, Clock clock) throws IOException {
        Objects.requireNonNull(input, "Session input must not be null");
        Objects.requireNonNull(lifetime, "Session lifetime must not be null");
        Objects.requireNonNull(clock, "Clock must not be null");

        DataInputStream data = new DataInputStream(input);
        byte[] token = new byte[TOKEN_LENGTH];

        try {
            if (data.readInt() != MAGIC) {
                throw new IOException("Unsupported local API session frame");
            }
            if (data.readUnsignedByte() != VERSION) {
                throw new IOException("Unsupported local API session frame version");
            }

            data.readFully(token);
            return new LinkSshLocalApiSession(token, lifetime, clock);
        } catch (EOFException exception) {
            EOFException truncated = new EOFException("Local API session frame is incomplete");
            truncated.initCause(exception);
            throw truncated;
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }
}
