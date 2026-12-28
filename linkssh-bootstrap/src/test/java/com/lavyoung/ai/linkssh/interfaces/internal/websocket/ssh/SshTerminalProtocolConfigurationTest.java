package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端协议组件的 Boot 装配、应用 JSON 策略及共享 Mapper 的替换边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalProtocolConfigurationTest {

    private static final String ACK = "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"7\"}";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
        .withUserConfiguration(SshTerminalProtocolConfiguration.class);

    @Test
    void applicationJsonPolicyAndBothSingletonCodecsAreActuallyAssembled() {
        runner.run(context -> {
            assertThat(context).hasNotFailed()
                .hasSingleBean(JsonMapper.class)
                .hasSingleBean(SshTerminalClientControlCodec.class)
                .hasSingleBean(SshTerminalServerControlCodec.class);
            JsonMapper json = context.getBean(JsonMapper.class);
            assertThat(json.isEnabled(StreamReadFeature.STRICT_DUPLICATE_DETECTION)).isTrue();
            assertThat(json.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)).isTrue();
            assertThat(json.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)).isTrue();
            assertThat(json.isEnabled(DeserializationFeature.ACCEPT_FLOAT_AS_INT)).isFalse();
            assertThat(json.isEnabled(MapperFeature.ALLOW_COERCION_OF_SCALARS)).isFalse();

            SshTerminalClientControlCodec client = context.getBean(SshTerminalClientControlCodec.class);
            SshTerminalServerControlCodec server = context.getBean(SshTerminalServerControlCodec.class);
            assertSame(client, context.getBean("sshTerminalClientControlCodec"));
            assertSame(server, context.getBean("sshTerminalServerControlCodec"));
            assertEquals(new SshTerminalClientControl.OutputAck(7), client.decode(ACK));
            assertEquals("{\"type\":\"RESIZED\",\"columns\":80,\"rows\":24}",
                server.encode(new SshTerminalServerControl.Resized(new SshTerminalSize(80, 24))));
        });
    }

    @Test
    void deploymentOverridesDoNotWeakenProtocolOrMutateTheSharedMapper() {
        runner.withPropertyValues(
                "spring.jackson.read.strict-duplicate-detection=false",
                "spring.jackson.deserialization.fail-on-trailing-tokens=false",
                "spring.jackson.serialization.indent-output=true")
            .run(context -> {
                assertThat(context).hasNotFailed();
                JsonMapper json = context.getBean(JsonMapper.class);
                assertThat(json.isEnabled(StreamReadFeature.STRICT_DUPLICATE_DETECTION)).isFalse();
                assertThat(json.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)).isFalse();
                assertThat(json.isEnabled(SerializationFeature.INDENT_OUTPUT)).isTrue();
                String duplicate = "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"1\",\"nextOffset\":\"7\"}";
                assertEquals("7", json.readTree(duplicate).get("nextOffset").asString());
                json.readTree(ACK + " {}");

                SshTerminalClientControlCodec client = context.getBean(SshTerminalClientControlCodec.class);
                SshTerminalServerControlCodec server = context.getBean(SshTerminalServerControlCodec.class);
                assertThrows(IllegalArgumentException.class, () -> client.decode(duplicate));
                assertThrows(IllegalArgumentException.class, () -> client.decode(ACK + " {}"));
                assertEquals("{\"type\":\"END\",\"nextOffset\":\"7\"}",
                    server.encode(new SshTerminalServerControl.End(7)));

                assertThat(json.isEnabled(StreamReadFeature.STRICT_DUPLICATE_DETECTION)).isFalse();
                assertThat(json.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)).isFalse();
                assertThat(json.writeValueAsString(json.createObjectNode().put("value", 7))).contains("\n");
            });
    }

    @Test
    void bothCodecsInheritTheExplicitlyReplacedMapperConstraints() {
        JsonFactory factory = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(10).build())
            .streamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(0).build())
            .build();
        JsonMapper replacement = JsonMapper.builder(factory).build();
        runner.withBean(JsonMapper.class, () -> replacement).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(JsonMapper.class);
            assertSame(replacement, context.getBean(JsonMapper.class));
            SshTerminalClientControlCodec client = context.getBean(SshTerminalClientControlCodec.class);
            SshTerminalServerControlCodec server = context.getBean(SshTerminalServerControlCodec.class);
            assertEquals(new SshTerminalClientControl.OutputAck(7), client.decode(ACK));
            IllegalArgumentException readFailure = assertThrows(IllegalArgumentException.class,
                () -> client.decode("{\"type\":\"PONG\",\"nonce\":\"e5884b1c-630e-47bb-9a77-3ab73051f2e3\"}"));
            assertThat(readFailure.getCause()).isInstanceOf(JacksonException.class);
            IllegalStateException writeFailure = assertThrows(IllegalStateException.class,
                () -> server.encode(new SshTerminalServerControl.End(7)));
            assertThat(writeFailure.getCause()).isInstanceOf(JacksonException.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"desktop-local", "protocol-test"})
    void protocolAssemblyIsIndependentOfDesktopProfileAndStartsNoStreamResources(String profile) {
        runner.withPropertyValues("spring.profiles.active=" + profile).run(context -> {
            assertThat(context).hasNotFailed()
                .hasSingleBean(SshTerminalClientControlCodec.class)
                .hasSingleBean(SshTerminalServerControlCodec.class)
                .doesNotHaveBean(SshTerminalStreamRegistry.class)
                .doesNotHaveBean(SshTerminalStreamService.class);
            assertEquals(new SshTerminalClientControl.OutputAck(7),
                context.getBean(SshTerminalClientControlCodec.class).decode(ACK));
        });
    }

    @Test
    void packageConfigurationIsDiscoveredWithoutRegisteringCodecClassesSeparately() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withUserConfiguration(ProtocolScanConfiguration.class)
            .run(context -> assertThat(context).hasNotFailed()
                .hasSingleBean(SshTerminalProtocolConfiguration.class)
                .hasSingleBean(SshTerminalClientControlCodec.class)
                .hasSingleBean(SshTerminalServerControlCodec.class));
    }

    @Test
    void missingMapperFailsAssemblyInsteadOfCreatingAHiddenFallback() {
        new ApplicationContextRunner()
            .withUserConfiguration(SshTerminalProtocolConfiguration.class)
            .run(context -> assertThat(context).hasFailed()
                .getFailure().hasRootCauseInstanceOf(org.springframework.beans.factory.NoSuchBeanDefinitionException.class));
    }

    /**
     * 仅扫描协议配置，避免本装配测试启动无关数据库或原生凭据组件。
     */
    @Configuration(proxyBeanMethods = false)
    @ComponentScan(basePackageClasses = SshTerminalProtocolConfiguration.class, useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = SshTerminalProtocolConfiguration.class))
    static class ProtocolScanConfiguration {
    }
}
