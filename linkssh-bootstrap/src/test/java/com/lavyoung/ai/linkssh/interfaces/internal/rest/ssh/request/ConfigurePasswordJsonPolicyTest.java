package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 从实际 application.yml 加载 Boot JSON 策略，不在测试中重新定义五个开关。
 */
class ConfigurePasswordJsonPolicyTest {
    private static final String VALID = """
        {"hostname":"example.test","port":22,"username":"operator","password":""}
        """.strip();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class));

    @Test
    void shouldAcceptTheDeclaredJsonContract() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            try (var request = context.getBean(JsonMapper.class).readValue(VALID, ConfigurePasswordRequest.class)) {
                assertThat(request.expectedEndpoint().hostname()).isEqualTo("example.test");
                assertThat(request.expectedEndpoint().port()).isEqualTo(22);
            }
        });
    }

    @ParameterizedTest(name = "reject {0}")
    @MethodSource("invalidDocuments")
    void shouldRejectInvalidInputUsingTheActualApplicationConfiguration(String description, String input) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var mapper = context.getBean(JsonMapper.class);
            assertThrows(JacksonException.class, () -> {
                try (var unexpected = mapper.readValue(input, ConfigurePasswordRequest.class)) {
                    // Close a successfully created request even when the rejection assertion fails.
                }
            });
        });
    }

    private static Stream<Arguments> invalidDocuments() {
        return Stream.of(
            Arguments.of("duplicate property", VALID.replace("\"port\":22", "\"port\":22,\"port\":23")),
            Arguments.of("unknown property", VALID.substring(0, VALID.length() - 1) + ",\"unexpected\":1}"),
            Arguments.of("another root value", VALID + "{}"),
            Arguments.of("numeric string", VALID.replace("\"port\":22", "\"port\":\"22\"")),
            Arguments.of("floating point integer", VALID.replace("\"port\":22", "\"port\":22.1"))
        );
    }
}
