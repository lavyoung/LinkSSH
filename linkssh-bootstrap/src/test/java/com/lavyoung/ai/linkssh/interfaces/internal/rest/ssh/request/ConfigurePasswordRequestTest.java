package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request;

import com.lavyoung.ai.linkssh.host.SshEndpoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证标准 JSON 绑定与请求持有的秘密数组生命周期，不访问外部凭据存储。
 */
class ConfigurePasswordRequestTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void shouldBindFlatJsonWithoutRemovingPasswordWhitespace() {
        // Publicly known synthetic input, never an actual SSH credential.
        try (var request = json.readValue("""
            {"hostname":"example.test","port":2222,"username":"operator","password":" \\u8bd5 "}
            """, ConfigurePasswordRequest.class)) {
            assertEquals(new SshEndpoint("example.test", 2222, "operator"), request.expectedEndpoint());
            char[] copy = request.copyPassword();
            try {
                assertArrayEquals(new char[]{' ', '\u8bd5', ' '}, copy);
            } finally {
                Arrays.fill(copy, '\0');
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"hostname", "port", "username", "password"})
    void shouldRejectMissingRequiredProperty(String missing) {
        var input = json.createObjectNode().put("hostname", "example.test").put("port", 22)
            .put("username", "operator").put("password", "");
        input.remove(missing);
        assertThrows(JacksonException.class, () -> json.readValue(input.toString(), ConfigurePasswordRequest.class));
    }

    @Test
    void shouldClearFactoryInputAndKeepAnIndependentPasswordCopy() {
        char[] input = new char[]{'x', ' '};
        try (var request = ConfigurePasswordRequest.fromJson("example.test", 22, "operator", input)) {
            assertArrayEquals(new char[2], input);
            char[] first = request.copyPassword();
            Arrays.fill(first, '\0');
            char[] second = request.copyPassword();
            try {
                assertArrayEquals(new char[]{'x', ' '}, second);
            } finally {
                Arrays.fill(second, '\0');
            }
            assertEquals("ConfigurePasswordRequest[redacted]", request.toString());
        } finally {
            Arrays.fill(input, '\0');
        }
    }

    @Test
    void shouldClearFactoryInputWhenEndpointValidationFails() {
        char[] input = new char[]{'x'};
        try {
            assertThrows(IllegalArgumentException.class, () ->
                ConfigurePasswordRequest.fromJson("example.test", 0, "operator", input));
            assertArrayEquals(new char[1], input);
        } finally {
            Arrays.fill(input, '\0');
        }
    }

    @Test
    void shouldRejectCopyingAfterAnIdempotentClose() {
        var request = ConfigurePasswordRequest.fromJson("example.test", 22, "operator", new char[0]);
        try {
            request.close();
            request.close();
            assertThrows(IllegalStateException.class, request::copyPassword);
        } finally {
            request.close();
        }
    }
}
