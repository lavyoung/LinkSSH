package com.lavyoung.ai.linkssh.interfaces.internal.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 解析入站协议中的完整 UUID 文本，不承担认证或资源授权。
 *
 * <p>接受大小写形式，拒绝缩写、空白和非规范结构。
 * 调用方自行决定是否额外要求小写，以及如何映射非法输入。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
public final class UuidText {

    private UuidText() {
    }

    /**
     * 解析完整的 8-4-4-4-12 UUID 文本。
     *
     * @param text 协议入口提供的 UUID 文本
     * @return 解析后的 UUID，不改变任何身份或连接状态
     * @throws NullPointerException     文本为空引用
     * @throws IllegalArgumentException 长度、结构或字符非法
     */
    public static UUID parseCanonical(String text) {
        Objects.requireNonNull(text, "UUID text must not be null");

        if (text.length() != 36) {
            throw new IllegalArgumentException("Invalid UUID text length");
        }

        UUID value;
        try {
            value = UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid UUID text format", e);
        }
        if (!value.toString().equalsIgnoreCase(text)) {
            throw new IllegalArgumentException("Noncanonical UUID text");
        }

        return value;
    }
}
