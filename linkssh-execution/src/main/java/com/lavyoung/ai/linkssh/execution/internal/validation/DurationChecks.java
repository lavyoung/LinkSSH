package com.lavyoung.ai.linkssh.execution.internal.validation;

import java.time.Duration;
import java.util.Objects;

/**
 * 提供 Execution 模块内部共用的时长校验与精确纳秒转换。
 *
 * <p>不规定默认值或业务上限。仅需要正数校验时使用 requirePositive；
 * 需要纳秒等待预算时使用 positiveNanos，并校验表示范围。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
public final class DurationChecks {

    /**
     * 禁止实例化纯校验工具。
     */
    private DurationChecks() {
    }

    /**
     * 要求时长非空且严格大于零。
     *
     * <p>参数名称只能使用代码中固定的安全描述，不传入凭据、
     * 终端正文或客户端提供的任意内容。</p>
     *
     * @param duration      待校验的时长
     * @param parameterName 用于诊断的固定参数名称
     * @return 校验通过的原时长对象
     * @throws NullPointerException     时长或参数名称为空时抛出
     * @throws IllegalArgumentException 时长为零或负数时抛出
     */
    public static Duration requirePositive(Duration duration, String parameterName) {
        Objects.requireNonNull(parameterName, "Duration parameter name must not be null");
        Objects.requireNonNull(duration, parameterName + " must not be null");

        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(parameterName + " must be positive");
        }

        return duration;
    }

    /**
     * 将严格为正的时长精确转换为纳秒等待预算。
     *
     * <p>复用正数校验。超过 long 纳秒表示范围时明确拒绝，
     * 保留原始溢出原因，不截断或使用替代值。</p>
     *
     * @param duration      待转换的正数时长
     * @param parameterName 用于诊断的固定参数名称
     * @return 严格大于零的纳秒数
     * @throws NullPointerException     时长或参数名称为空时抛出
     * @throws IllegalArgumentException 时长非正数或无法表示为纳秒时抛出
     */
    public static long positiveNanos(Duration duration, String parameterName) {
        requirePositive(duration, parameterName);

        try {
            return duration.toNanos();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException(parameterName + " is too large", overflow);
        }
    }
}
