package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.MessageSource;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.web.servlet.LocaleResolver;

import java.util.Locale;
import java.util.Objects;

/**
 * 唯一的 API 文案解析入口；支持语言规范化和安全兜底，无可变的当前语言字段。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class I18n {
    private final MessageSource messages;
    private final LocaleResolver locales;

    /**
     * 创建无请求状态的文案解析组件。
     *
     * @param messages 共享资源解析器
     * @param locales  共享请求语言解析器
     */
    public I18n(MessageSource messages, LocaleResolver locales) {
        this.messages = Objects.requireNonNull(messages);
        this.locales = Objects.requireNonNull(locales);
    }

    /**
     * @return 当前 MVC 请求语言；没有请求上下文时默认中文
     */
    public Locale locale() {
        LocaleContext context = LocaleContextHolder.getLocaleContext();
        return normalize(context == null ? null : context.getLocale());
    }

    /**
     * 显式解析尚未进入 MVC 的请求。
     *
     * @param request 前置过滤器请求
     * @return 与 MVC 相同规则的语言
     */
    public Locale locale(HttpServletRequest request) {
        return normalize(locales.resolveLocale(request));
    }

    /**
     * 将受支持语言族映射为固定标签，其他语言使用中文。
     *
     * @param locale 待规范化语言，允许缺省
     * @return 仅限 zh-CN/en-US
     */
    public static Locale normalize(Locale locale) {
        return locale != null && "en".equals(locale.getLanguage()) ? Locale.US : Locale.SIMPLIFIED_CHINESE;
    }

    /**
     * 解析受控资源键，缺键返回通用说明，不输出原始键或异常。
     *
     * @param key    定义提供的受控键
     * @param title  是否解析标题，否则解析详情
     * @param locale 本次语言
     * @return 安全文案，不接受秘密插值参数
     */
    public String text(String key, boolean title, Locale locale) {
        try {
            return messages.getMessage(key, null, normalize(locale));
        } catch (NoSuchMessageException missing) {
            return messages.getMessage(title ? "problems.generic.title" : "problems.generic.detail",
                null, title ? "Request failed" : "The request could not be completed.", normalize(locale));
        }
    }
}
