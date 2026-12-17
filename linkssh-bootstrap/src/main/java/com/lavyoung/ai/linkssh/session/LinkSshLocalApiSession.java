package com.lavyoung.ai.linkssh.session;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 校验本次本地运行会话的短期 API 访问令牌。
 *
 * <p>令牌必须由受控启动通道提供。本对象只保留令牌摘要，
 * 不读取输入通道、不处理 HTTP，也不管理 SSH 登录凭据。</p>
 *
 * <p>输入数组由调用方清理；调用期间不得并发修改。
 * 内部临时摘要由本对象清理。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class LinkSshLocalApiSession implements AutoCloseable {

    /**
     * 受控启动令牌固定为 32 字节密码学随机值。
     */
    private static final int TOKEN_LENGTH = 32;

    /**
     * 单个本地会话允许的最长有效期。
     */
    private static final Duration MAX_LIFETIME = Duration.ofMinutes(30);

    /**
     * 后端生成的调用者会话身份，不作为认证凭证。
     */
    private final UUID callerSessionId;

    /**
     * 用于检查会话有效期的服务端时钟。
     */
    private final Clock clock;

    /**
     * 会话失效时间，普通认证请求不会延长此时间。
     */
    private final Instant expiresAt;

    /**
     * 受控启动令牌的 SHA-256 摘要。
     */
    private final byte[] tokenDigest;

    /**
     * 表示当前对象已经关闭或检测到过期。
     */
    private boolean closed;

    /**
     * 根据受控启动令牌创建本地访问会话。
     *
     * <p>不修改或长期持有传入令牌数组。
     * 调用方负责保证令牌来自密码学安全随机源。</p>
     *
     * @param token    受控启动通道提供的 32 字节随机令牌
     * @param lifetime 正数有效期，最长三十分钟
     * @param clock    服务端时钟，测试时可以替换
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当令牌长度或有效期不合法时抛出
     * @throws IllegalStateException    当运行时无法提供 SHA-256 时抛出
     */
    LinkSshLocalApiSession(byte[] token, Duration lifetime, Clock clock) {
        Objects.requireNonNull(token, "Local API token must not be null");
        Objects.requireNonNull(lifetime, "Session lifetime must not be null");
        this.clock = Objects.requireNonNull(clock, "Clock must not be null");

        if (token.length != TOKEN_LENGTH) {
            throw new IllegalArgumentException("Local API token must contain 32 bytes");
        }
        if (lifetime.isZero() || lifetime.isNegative() || lifetime.compareTo(MAX_LIFETIME) > 0) {
            throw new IllegalArgumentException("Session lifetime must be positive and at most 30 minutes");
        }

        this.expiresAt = clock.instant().plus(lifetime);
        this.callerSessionId = UUID.randomUUID();
        this.tokenDigest = digest(token);
    }

    /**
     * 校验令牌，并在有效时返回当前调用者会话身份。
     *
     * <p>错误令牌不会关闭合法会话。到期或关闭后始终拒绝认证。
     * 输入数组由调用方清理，本方法不修改它。</p>
     *
     * @param suppliedToken 本次请求提供的短生命周期令牌数组
     * @return 认证成功时返回稳定会话 UUID，否则为空
     * @throws NullPointerException  当令牌数组为空时抛出
     * @throws IllegalStateException 当运行时无法提供 SHA-256 时抛出
     */
    synchronized Optional<UUID> authenticate(byte[] suppliedToken) {
        Objects.requireNonNull(suppliedToken, "Supplied token must not be null");
        if (closed) {
            return Optional.empty();
        }
        if (!clock.instant().isBefore(expiresAt)) {
            this.close();
            return Optional.empty();
        }
        if (suppliedToken.length != TOKEN_LENGTH) {
            return Optional.empty();
        }

        byte[] suppliedDigest = digest(suppliedToken);
        try {
            return MessageDigest.isEqual(tokenDigest, suppliedDigest) ?
                Optional.of(callerSessionId) : Optional.empty();
        } finally {
            Arrays.fill(suppliedDigest, (byte) 0);
        }
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            Arrays.fill(tokenDigest, (byte) 0);
        }
    }

    /**
     * 避免默认对象输出包含会话内部信息。
     *
     * @return 固定的脱敏描述
     */
    @Override
    public String toString() {
        return "LinkSshLocalApiSession[redacted]";
    }

    /**
     * 使用 JDK 提供的 SHA-256 计算摘要。
     *
     * @param value 需要计算摘要的字节数组
     * @return 新创建的摘要数组，由持有方清理
     * @throws IllegalStateException 当运行时缺少必需算法时抛出
     */
    private static byte[] digest(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Required SHA-256 digest is unavailable", exception);
        }
    }
}
