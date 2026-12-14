package com.lavyoung.ai.linkssh.host.internal.domain;

import java.util.Objects;

/**
 * 表示用户可识别的主机显示名称。
 *
 * <p>显示名称会自动移除首尾空白，但不允许为 {@code null}、空字符串或仅包含
 * 空白字符。该名称只用于用户界面展示，不参与 SSH 地址解析。</p>
 *
 * @param value 规范化后的主机显示名称
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record HostDisplayName(String value) {

    /**
     * 创建主机显示名称。
     *
     * @throws NullPointerException     当名称为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称为空或只包含空白字符时抛出
     */
    public HostDisplayName {
        Objects.requireNonNull(value, "Host display name must not be null");

        value = value.strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Host display name must not be blank");
        }
    }
}
