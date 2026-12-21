package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 使用实际 Boot 绑定验证默认值、部署覆盖和启动拒绝。
 */
class SshTimeoutPropertiesTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(SshWebConfiguration.class);

    @Test
    void bindsDefaultsAtTheSingleSource() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(SshTimeoutProperties.class);
            assertThat(properties.probe()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.connect()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.authentication()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.close()).isEqualTo(Duration.ofSeconds(5));
        });
    }

    @Test
    void bindsIndependentOverridesWithoutChangingPublicProbeLimit() {
        runner.withPropertyValues("linkssh.ssh.timeouts.probe=30s", "linkssh.ssh.timeouts.connect=3s",
            "linkssh.ssh.timeouts.authentication=4s", "linkssh.ssh.timeouts.close=2s").run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(SshTimeoutProperties.class);
            assertThat(properties.probe()).isEqualTo(SshHostKeyManagement.MAX_PROBE_TIMEOUT);
            assertThat(properties.connect()).isEqualTo(Duration.ofSeconds(3));
            assertThat(properties.authentication()).isEqualTo(Duration.ofSeconds(4));
            assertThat(properties.close()).isEqualTo(Duration.ofSeconds(2));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"probe=31s", "probe=0s", "connect=-1s", "authentication=0s", "close=bad", "close=999999999999999999s"})
    void rejectsInvalidDeploymentValueAtStartup(String setting) {
        runner.withPropertyValues("linkssh.ssh.timeouts." + setting).run(context -> assertThat(context).hasFailed());
    }
}
