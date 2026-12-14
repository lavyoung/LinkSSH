package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * LinkSSH 应用程序上下文测试。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@SpringBootTest
class LinkSshApplicationTest {

    private static final SshHostKeyFingerprint FINGERPRINT =
            new SshHostKeyFingerprint(
                    "SHA256:AbCdEf0123456789012345678901234567890123456"
            );

    @TempDir
    private static Path temporaryDirectory;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private Flyway flyway;

    @Autowired
    private HostManagement hostManagement;

    @DynamicPropertySource
    static void configureDataDirectory(DynamicPropertyRegistry registry) {
        registry.add(
                "linkssh.storage.directory",
                () -> temporaryDirectory.toString()
        );
    }

    /**
     * 验证数据库迁移、Repository 和主机管理用例能够完成整体装配。
     */
    @Test
    void shouldLoadContextAndPersistHostThroughPublicApi() {
        CredentialReference credentialReference =
                new CredentialReference(UUID.randomUUID());
        HostManagement.CreateCommand command = new HostManagement.CreateCommand(
                "Production Server",
                "server.example.com",
                22,
                "deploy",
                credentialReference,
                FINGERPRINT
        );

        HostId hostId = hostManagement.create(command);

        HostManagement.Details details = hostManagement.findById(hostId)
                .orElseThrow();
        assertThat(dataSource).isNotNull();
        assertThat(flyway.info().current().getVersion().getVersion())
                .isEqualTo("1");
        assertThat(details.hostId()).isEqualTo(hostId);
        assertThat(details.displayName()).isEqualTo("Production Server");
        assertThat(details.hostname()).isEqualTo("server.example.com");
        assertThat(details.port()).isEqualTo(22);
        assertThat(details.username()).isEqualTo("deploy");
        assertThat(details.credentialReference())
                .isEqualTo(credentialReference);
        assertThat(details.expectedHostKeyFingerprint())
                .isEqualTo(FINGERPRINT);
    }
}
