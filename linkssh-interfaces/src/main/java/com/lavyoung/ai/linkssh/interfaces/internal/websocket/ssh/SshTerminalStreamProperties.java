package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * 终端流使用的有限预算，默认值集中维护，不接受客户端指定。
 *
 * @param attachTimeout   从成功打开起等待绑定的预算
 * @param checkInterval   生命周期检查周期
 * @param shutdownTimeout 流整体停机预算
 * @param ackTimeout      每块输出的消费确认预算
 * @param writeTimeout    输入及尺寸操作预算
 * @param readTimeout     单次有限读取预算
 * @param pingInterval    心跳间隔
 * @param pongTimeout     心跳回应预算
 * @param sendTimeout     发送互斥和容器发送的配置预算
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@ConfigurationProperties("linkssh.ssh.terminal.stream")
@Validated
public record SshTerminalStreamProperties(
    @DefaultValue("10s") @NotNull @DurationMin(nanos = 1) @DurationMax(nanos = Long.MAX_VALUE) Duration attachTimeout,
    @DefaultValue("1s") @NotNull @DurationMin(nanos = 1) @DurationMax(nanos = Long.MAX_VALUE) Duration checkInterval,
    @DefaultValue("5s") @NotNull @DurationMin(nanos = 1) @DurationMax(nanos = Long.MAX_VALUE) Duration shutdownTimeout,
    @DefaultValue("30s") @NotNull @DurationMin(nanos = 1) @DurationMax(nanos = Long.MAX_VALUE) Duration ackTimeout,
    @DefaultValue("5s") @NotNull @DurationMin(nanos = 1) @DurationMax(nanos = Long.MAX_VALUE) Duration writeTimeout,
    @DefaultValue("1s") @NotNull @DurationMin(nanos = 1) @DurationMax(nanos = Long.MAX_VALUE) Duration readTimeout,
    @DefaultValue("15s") @NotNull @DurationMin(nanos = 1) @DurationMax(nanos = Long.MAX_VALUE) Duration pingInterval,
    @DefaultValue("10s") @NotNull @DurationMin(nanos = 1) @DurationMax(nanos = Long.MAX_VALUE) Duration pongTimeout,
    @DefaultValue("5s") @NotNull @DurationMin(millis = 1) @DurationMax(millis = Integer.MAX_VALUE) Duration sendTimeout) {

    /**
     * @return 检查周期不超过打开后的共享绑定预算；空值交给字段约束报告
     */
    @AssertTrue(message = "Check interval must not exceed attach timeout")
    public boolean isCheckIntervalWithinAttachTimeout() {
        return attachTimeout == null || checkInterval == null || checkInterval.compareTo(attachTimeout) <= 0;
    }

    /**
     * @return 单次读取不能阻止 ACK 和心跳期限检查；空值交给字段约束报告
     */
    @AssertTrue(message = "Read timeout must not exceed acknowledgement or heartbeat timeout")
    public boolean isReadWithinResponseTimeouts() {
        return readTimeout == null || ackTimeout == null || pongTimeout == null
            || readTimeout.compareTo(ackTimeout) <= 0 && readTimeout.compareTo(pongTimeout) <= 0;
    }
}
