package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 保留错误描述的格式、长度、空值和状态边界验证。
 */
class HttpProblemSpecTest {
    @ParameterizedTest
    @ValueSource(strings = {"", "EXECUTION", "execution.FAILURE", "EXECUTION.failure",
        "EXECUTION.FAILURE ", "EXECUTION.FAILURE\n", "EXECUTION..FAILURE"})
    void rejectsCodesTheClientCannotRecognize(String code) {
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(HttpStatus.CONFLICT, code, "Rejected", "Cannot complete."));
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 302})
    void rejectsNonErrorStatus(int status) {
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(HttpStatus.valueOf(status), "TEST.INVALID", "Rejected", "Cannot complete."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n"})
    void rejectsBlankTexts(String text) {
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(HttpStatus.CONFLICT, "TEST.INVALID", text, "Cannot complete."));
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(HttpStatus.CONFLICT, "TEST.INVALID", "Rejected", text));
    }

    @Test
    void enforcesNullAndLengthBoundaries() {
        assertThrows(NullPointerException.class, () -> new HttpProblemSpec(null, "TEST.INVALID", "Rejected", "Cannot complete."));
        assertThrows(NullPointerException.class, () -> new HttpProblemSpec(HttpStatus.CONFLICT, null, "Rejected", "Cannot complete."));
        assertThrows(NullPointerException.class, () -> new HttpProblemSpec(HttpStatus.CONFLICT, "TEST.INVALID", null, "Cannot complete."));
        assertThrows(NullPointerException.class, () -> new HttpProblemSpec(HttpStatus.CONFLICT, "TEST.INVALID", "Rejected", null));
        String longest = "EXECUTION." + "A".repeat(118);
        assertEquals(128, longest.length());
        assertEquals(longest, new HttpProblemSpec(HttpStatus.CONFLICT, longest, "Rejected", "Cannot complete.").code());
        assertThrows(IllegalArgumentException.class, () -> new HttpProblemSpec(HttpStatus.CONFLICT, longest + "A", "Rejected", "Cannot complete."));
    }
}
