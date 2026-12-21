package com.lavyoung.ai.linkssh.interfaces;

import org.springframework.http.HttpStatus;

/**
 * HTTP 问题的稳定定义；供入站适配器共享，不用于业务领域。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface HttpProblemDefinition {
    /**
     * @return 对外 HTTP 错误状态
     */
    HttpStatus status();

    /**
     * @return 显式定义的稳定错误码，不能由枚举名字推导
     */
    String code();

    /**
     * @return 问题标题的资源键
     */
    default String titleKey() {
        return "problems." + code() + ".title";
    }

    /**
     * @return 问题详情的资源键
     */
    default String detailKey() {
        return "problems." + code() + ".detail";
    }
}
