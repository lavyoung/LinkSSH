package com.lavyoung.ai.linkssh.host.internal.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证 {@link HostDisplayName} 的规范化与必填约束。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class HostDisplayNameTest {

    @Test
    void shouldRemoveSurroundingWhitespace() {
        HostDisplayName displayName = new HostDisplayName("  Production Server  ");

        assertEquals("Production Server", displayName.value());
    }

    @Test
    void shouldPreserveMeaningfulInternalWhitespace() {
        HostDisplayName displayName = new HostDisplayName("Production  Server");

        assertEquals("Production  Server", displayName.value());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t", "\n"})
    void shouldRejectBlankDisplayName(String value) {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> new HostDisplayName(value)
        );

        assertEquals("Host display name must not be blank", exception.getMessage());
    }

    @Test
    void shouldRejectNullDisplayName() {
        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> new HostDisplayName(null)
        );

        assertEquals("Host display name must not be null", exception.getMessage());
    }
}
