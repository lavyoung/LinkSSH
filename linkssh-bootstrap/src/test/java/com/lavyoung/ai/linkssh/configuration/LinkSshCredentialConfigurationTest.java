package com.lavyoung.ai.linkssh.configuration;

import com.lavyoung.ai.linkssh.directory.LinkSshCredentialDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证凭据目录的 Profile 装配、独占访问与 Spring 关闭释放行为。
 *
 * <p>仅装配目录配置，使用真实临时目录，不访问平台密钥链和用户数据。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class LinkSshCredentialConfigurationTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void shouldNotCreateCredentialResourcesWithoutLocalWindowsProfile() {
        new ApplicationContextRunner().withUserConfiguration(LinkSshCredentialConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(LinkSshCredentialDirectory.class);
                    assertThat(context).doesNotHaveBean("linkSshCredentialDirectory");
                });
    }

    @Test
    void shouldExposeCanonicalDirectoryAndReleaseLockWhenContextCloses() throws IOException {
        Path configured = temporaryDirectory.resolve("credentials");
        AtomicReference<LinkSshCredentialDirectory> lifecycle = new AtomicReference<>();
        runner(configured).run(context -> {
            assertThat(context).hasNotFailed();
            LinkSshCredentialDirectory resource = context.getBean(LinkSshCredentialDirectory.class);
            lifecycle.set(resource);
            assertThat(context.getBean("linkSshCredentialDirectory", Path.class))
                    .isEqualTo(configured.toRealPath()).isEqualTo(resource.directory());
            assertThrows(OverlappingFileLockException.class,
                    () -> LinkSshCredentialDirectory.open(configured));
        });

        assertThrows(IllegalStateException.class, () -> lifecycle.get().directory());
        assertThat(Files.isRegularFile(configured.resolve(".writer.lock"))).isTrue();
        try (var reopened = LinkSshCredentialDirectory.open(configured)) {
            assertThat(reopened.directory()).isEqualTo(configured.toRealPath());
        }
    }

    @Test
    void shouldRejectSecondContextWithoutReleasingFirstContextsLock() {
        Path configured = temporaryDirectory.resolve("credentials");
        runner(configured).run(first -> {
            assertThat(first).hasNotFailed();
            Path expected = first.getBean("linkSshCredentialDirectory", Path.class);
            runner(configured).run(second -> {
                assertThat(second).hasFailed();
                assertThat(second.getStartupFailure()).hasRootCauseInstanceOf(OverlappingFileLockException.class);
            });
            assertThat(first.getBean(LinkSshCredentialDirectory.class).directory()).isEqualTo(expected);
            assertThrows(OverlappingFileLockException.class,
                    () -> LinkSshCredentialDirectory.open(configured));
        });
        runner(configured).run(reopened -> assertThat(reopened).hasNotFailed());
    }

    private ApplicationContextRunner runner(Path directory) {
        return new ApplicationContextRunner()
                .withUserConfiguration(LinkSshCredentialConfiguration.class)
                .withPropertyValues("spring.profiles.active=local-windows",
                        "linkssh.credentials.directory=" + directory);
    }
}
