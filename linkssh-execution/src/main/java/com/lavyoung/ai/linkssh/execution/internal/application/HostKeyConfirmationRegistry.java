package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshHostKeyProbePort;
import com.lavyoung.ai.linkssh.execution.internal.validation.DurationChecks;
import com.lavyoung.ai.linkssh.host.HostId;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * 暂存等待用户确认的服务器公钥观察结果。
 *
 * <p>记录绑定受控调用者会话和主机，具有有效期、容量上限与单次消费语义。
 * 本类不保存服务器信任，也不访问数据库或网络。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
final class HostKeyConfirmationRegistry {

    /**
     * 用于判断确认记录有效期的服务端时钟。
     */
    private final Clock clock;

    /**
     * 每条确认记录的有效时长。
     */
    private final Duration lifetime;

    /**
     * 最多保留的未过期记录数量。
     */
    private final int capacity;

    /**
     * 待确认记录；所有访问均由当前实例的同步锁保护。
     */
    private final Map<UUID, Pending> pending = new HashMap<>();

    /**
     * 创建最多保存 256 条记录、有效期为两分钟的注册表。
     */
    HostKeyConfirmationRegistry() {
        this(Clock.systemUTC(), Duration.ofMinutes(2), 256);
    }

    /**
     * 使用指定时钟、有效期和容量创建注册表。
     *
     * @param clock    服务端时钟，测试时可以替换
     * @param lifetime 正数有效期，最长五分钟
     * @param capacity 容量上限，取值为 1 至 1024
     * @throws NullPointerException     当时钟或有效期为空时抛出
     * @throws IllegalArgumentException 当有效期或容量超出范围时抛出
     */
    HostKeyConfirmationRegistry(Clock clock, Duration lifetime, int capacity) {
        this.clock = Objects.requireNonNull(clock, "Clock must not be null");
        this.lifetime = DurationChecks.requirePositive(lifetime, "Confirmation lifetime");

        if (lifetime.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException("Confirmation lifetime must not exceed five minutes");
        }
        if (capacity < 1 || capacity > 1024) {
            throw new IllegalArgumentException("Confirmation capacity must be between 1 and 1024");
        }
        this.capacity = capacity;
    }

    /**
     * 为一次公钥观察签发短期确认标识。
     *
     * <p>容量已满时不驱逐其他尚未过期的记录，由上层返回明确的繁忙状态。</p>
     *
     * @param callerSessionId 经可信入口验证的调用者会话标识
     * @param hostId          本次探测的主机标识
     * @param observation     后端实际探测到的公钥观察结果
     * @return 确认标识及有效期；容量已满时为空
     * @throws NullPointerException 当任一参数为空时抛出
     */
    synchronized Optional<Challenge> issue(UUID callerSessionId, HostId hostId, SshHostKeyProbePort.Observation observation) {
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(hostId, "Host id must not be null");
        Objects.requireNonNull(observation, "Observation must not be null");

        Instant now = clock.instant();
        removeExpired(now);
        if (pending.size() >= capacity) {
            return Optional.empty();
        }

        UUID confirmationId;
        do {
            confirmationId = UUID.randomUUID();
        } while (pending.containsKey(confirmationId));

        Instant expiresAt = now.plus(lifetime);
        pending.put(confirmationId, new Pending(callerSessionId, hostId, observation, expiresAt));
        return Optional.of(new Challenge(confirmationId, expiresAt));
    }

    /**
     * 校验归属并单次消费确认记录。
     *
     * <p>调用者或主机不符时保留原记录，避免错误请求使他人的确认失效。
     * 成功取出后立即删除，后续持久化失败也不恢复确认标识。</p>
     *
     * @param confirmationId  用户提交的确认标识
     * @param callerSessionId 经可信入口验证的当前调用者会话标识
     * @param hostId          当前请求确认的主机标识
     * @return 有效且归属匹配的记录；不存在、过期或归属不符时为空
     * @throws NullPointerException 当任一参数为空时抛出
     */
    synchronized Optional<Pending> consume(UUID confirmationId, UUID callerSessionId, HostId hostId) {
        Objects.requireNonNull(confirmationId, "Confirmation id must not be null");
        Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
        Objects.requireNonNull(hostId, "Host id must not be null");

        removeExpired(clock.instant());
        Pending confirmation = pending.get(confirmationId);
        if (confirmation == null || !confirmation.callerSessionId.equals(callerSessionId) || !confirmation.hostId.equals(hostId)) {
            return Optional.empty();
        }

        pending.remove(confirmationId);
        return Optional.of(confirmation);
    }

    /**
     * 清除已经到达或超过有效期的记录。
     *
     * @param now 当前服务端时间
     */
    private void removeExpired(Instant now) {
        pending.values().removeIf(value -> !now.isBefore(value.expiresAt()));
    }

    /**
     * 提供给上层用例的确认标识及有效期。
     *
     * @param confirmationId 不可猜测的单次确认标识
     * @param expiresAt      服务端有效期截止时间
     */
    record Challenge(UUID confirmationId, Instant expiresAt) {

        /**
         * 避免确认标识被默认对象输出写入日志。
         *
         * @return 不包含确认标识的固定描述
         */
        @Override
        public String toString() {
            return "HostKeyConfirmationChallenge[redacted]";
        }
    }

    /**
     * 后端保存的待确认上下文，不直接作为 HTTP 响应。
     *
     * @param callerSessionId 创建记录的受控调用者会话
     * @param hostId          探测时的主机标识
     * @param observation     探测时的地址快照、密钥类型及指纹
     * @param expiresAt       有效期截止时间
     */
    record Pending(UUID callerSessionId, HostId hostId,
                   SshHostKeyProbePort.Observation observation, Instant expiresAt) {
    }
}
