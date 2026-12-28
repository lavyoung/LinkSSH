package com.lavyoung.ai.linkssh.interfaces.internal.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证协议 UUID 文本的完整形式、大小写及非法输入边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class UuidTextTest {

    @Test
    void canonicalTextAcceptsCaseWithoutChangingTheIdentifier() {
        String text = "e5884b1c-630e-47bb-9a77-3ab73051f2e3";
        UUID expected = UUID.fromString(text);
        assertEquals(expected, UuidText.parseCanonical(text));
        assertEquals(expected, UuidText.parseCanonical(text.toUpperCase(Locale.ROOT)));
        assertEquals(new UUID(0, 0), UuidText.parseCanonical("00000000-0000-0000-0000-000000000000"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "1-1-1-1-1", "e5884b1c630e47bb9a773ab73051f2e3",
        " e5884b1c-630e-47bb-9a77-3ab73051f2e3",
        "e5884b1c-630e-47bb-9a77-3ab73051f2e3 ",
        "z5884b1c-630e-47bb-9a77-3ab73051f2e3",
        "e5884b1c_630e_47bb_9a77_3ab73051f2e3",
        "e5884b1c-630e-47bb-9a77-3ab73051f2e",
        "e5884b1c-630e-47bb-9a77-3ab73051f2e30"
    })
    void rejectsAbbreviatedMalformedAndPaddedText(String text) {
        assertThrows(IllegalArgumentException.class, () -> UuidText.parseCanonical(text));
    }

    @Test
    void nullTextIsAProgrammingError() {
        assertThrows(NullPointerException.class, () -> UuidText.parseCanonical(null));
    }
}
