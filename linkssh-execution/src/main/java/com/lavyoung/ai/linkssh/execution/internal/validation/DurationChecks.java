package com.lavyoung.ai.linkssh.execution.internal.validation;

import java.time.Duration;
import java.util.Objects;

/**
 * 提供 Execution 模块内部共用的时长基础校验。
 *
 * <p>只校验非空与正数，不规定默认值、业务上限或时间单位转换。
 * 无状态，不依赖 Spring，不作为跨模块公开 API。</p>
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
     * @throws NullPointerException     当时长或参数名称为空时抛出
     * @throws IllegalArgumentException 当时长为零或负数时抛出
     */
    public static Duration requirePositive(Duration duration, String parameterName) {
        Objects.requireNonNull(parameterName, "Duration parameter name must not be null");
        Objects.requireNonNull(duration, parameterName + " must not be null");

        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(parameterName + " must be positive");
        }

        return duration;
    }
}
