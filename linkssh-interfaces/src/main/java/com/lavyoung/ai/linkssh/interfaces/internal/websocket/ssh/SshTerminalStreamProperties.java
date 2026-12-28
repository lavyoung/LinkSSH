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
 * 集中维护终端流发布后的绑定期限与生命周期检查周期。
 *
 * <p>由 Spring Boot 绑定部署配置，并在装配时执行 Bean Validation。
 * 两项时长必须为正且能够表示为 long 纳秒，检查周期不能超过绑定预算。
 * 本配置不启动调度任务，也不代替操作入口的即时截止时间检查。</p>
 *
 * @param attachTimeout 从发布 WAITING_ATTACH 起计算的绑定与握手共享预算
 * @param checkInterval 生命周期检查任务的执行间隔，不是精确回收时限
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Validated
@ConfigurationProperties("linkssh.ssh.terminal.stream")
public record SshTerminalStreamProperties(
    @DefaultValue("10s") @NotNull @DurationMin(nanos = 1)
    @DurationMax(nanos = Long.MAX_VALUE) Duration attachTimeout,
    @DefaultValue("1s") @NotNull @DurationMin(nanos = 1)
    @DurationMax(nanos = Long.MAX_VALUE) Duration checkInterval) {

    /**
     * 校验检查周期与绑定预算的关系。
     *
     * <p>空值由各字段的 NotNull 约束报告，避免重复错误。</p>
     *
     * @return 检查周期未超过绑定预算；空值交由字段约束处理
     */
    @AssertTrue(message = "Check interval must not exceed attach timeout")
    public boolean isCheckIntervalWithinAttachTimeout() {
        return attachTimeout == null || checkInterval == null
            || checkInterval.compareTo(attachTimeout) <= 0;
    }
}
