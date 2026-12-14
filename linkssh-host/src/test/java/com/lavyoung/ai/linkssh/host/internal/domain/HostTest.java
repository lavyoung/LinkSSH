package com.lavyoung.ai.linkssh.host.internal.domain;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证 {@link Host} 的身份、状态变更和失败原子性。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class HostTest {

    private static final SshHostKeyFingerprint FINGERPRINT = new SshHostKeyFingerprint(
            "SHA256:AbCdEf0123456789012345678901234567890123456"
    );

    private final CredentialReference credentialReference =
            new CredentialReference(UUID.randomUUID());

    @Test
    void shouldCreateHostWithStableIdentityAndNormalizedValues() {
        Host host = Host.create(
                "  Production Server  ",
                "  server.example.com  ",
                22,
                "  deploy  ",
                credentialReference,
                FINGERPRINT
        );

        assertAll(
                () -> assertNotNull(host.id()),
                () -> assertEquals("Production Server", host.displayName().value()),
                () -> assertSame(host.id(), host.connectionTarget().hostId()),
                () -> assertEquals("server.example.com", host.connectionTarget().hostname()),
                () -> assertEquals(22, host.connectionTarget().port()),
                () -> assertEquals("deploy", host.connectionTarget().username()),
                () -> assertSame(
                        credentialReference,
                        host.connectionTarget().credentialReference()
                ),
                () -> assertSame(
                        FINGERPRINT,
                        host.connectionTarget().expectedHostKeyFingerprint()
                )
        );
    }

    @Test
    void shouldReconstituteExistingHostWithoutChangingIdentity() {
        HostId hostId = HostId.newId();

        Host host = Host.reconstitute(
                hostId,
                "Production Server",
                "server.example.com",
                22,
                "deploy",
                credentialReference,
                FINGERPRINT
        );

        assertSame(hostId, host.id());
        assertSame(hostId, host.connectionTarget().hostId());
    }

    @Test
    void shouldRenameHostWithoutChangingIdentityOrConnection() {
        Host host = createHost();
        HostId originalId = host.id();
        SshConnectionTarget originalTarget = host.connectionTarget();

        host.rename("  Database Server  ");

        assertAll(
                () -> assertSame(originalId, host.id()),
                () -> assertEquals("Database Server", host.displayName().value()),
                () -> assertSame(originalTarget, host.connectionTarget())
        );
    }

    @Test
    void shouldKeepDisplayNameWhenRenameIsRejected() {
        Host host = createHost();
        HostDisplayName originalName = host.displayName();

        assertThrows(IllegalArgumentException.class, () -> host.rename("  "));

        assertSame(originalName, host.displayName());
    }

    @Test
    void shouldChangeConnectionWithoutChangingHostIdentity() {
        Host host = createHost();
        HostId originalId = host.id();
        CredentialReference newCredentialReference =
                new CredentialReference(UUID.randomUUID());
        SshHostKeyFingerprint newFingerprint = new SshHostKeyFingerprint(
                "SHA256:ZbCdEf0123456789012345678901234567890123456"
        );

        host.changeConnection(
                "database.example.com",
                2222,
                "database-admin",
                newCredentialReference,
                newFingerprint
        );

        assertAll(
                () -> assertSame(originalId, host.id()),
                () -> assertSame(originalId, host.connectionTarget().hostId()),
                () -> assertEquals("database.example.com", host.connectionTarget().hostname()),
                () -> assertEquals(2222, host.connectionTarget().port()),
                () -> assertEquals("database-admin", host.connectionTarget().username()),
                () -> assertSame(
                        newCredentialReference,
                        host.connectionTarget().credentialReference()
                ),
                () -> assertSame(
                        newFingerprint,
                        host.connectionTarget().expectedHostKeyFingerprint()
                )
        );
    }

    @Test
    void shouldKeepConnectionWhenChangeIsRejected() {
        Host host = createHost();
        SshConnectionTarget originalTarget = host.connectionTarget();

        assertThrows(
                IllegalArgumentException.class,
                () -> host.changeConnection(
                        "database.example.com",
                        0,
                        "database-admin",
                        credentialReference,
                        FINGERPRINT
                )
        );

        assertSame(originalTarget, host.connectionTarget());
    }

    @Test
    void shouldUpdateConfigurationAtomically() {
        Host host = createHost();
        HostId originalId = host.id();
        CredentialReference newCredentialReference =
                new CredentialReference(UUID.randomUUID());
        SshHostKeyFingerprint newFingerprint = new SshHostKeyFingerprint(
                "SHA256:ZbCdEf0123456789012345678901234567890123456"
        );

        host.updateConfiguration(
                "  Database Server  ",
                "  database.example.com  ",
                2222,
                "  database-admin  ",
                newCredentialReference,
                newFingerprint
        );

        assertAll(
                () -> assertSame(originalId, host.id()),
                () -> assertEquals("Database Server", host.displayName().value()),
                () -> assertSame(originalId, host.connectionTarget().hostId()),
                () -> assertEquals("database.example.com", host.connectionTarget().hostname()),
                () -> assertEquals(2222, host.connectionTarget().port()),
                () -> assertEquals("database-admin", host.connectionTarget().username()),
                () -> assertSame(
                        newCredentialReference,
                        host.connectionTarget().credentialReference()
                ),
                () -> assertSame(
                        newFingerprint,
                        host.connectionTarget().expectedHostKeyFingerprint()
                )
        );
    }

    @Test
    void shouldKeepEntireConfigurationWhenAtomicUpdateIsRejected() {
        Host host = createHost();
        HostDisplayName originalDisplayName = host.displayName();
        SshConnectionTarget originalTarget = host.connectionTarget();

        assertThrows(
                IllegalArgumentException.class,
                () -> host.updateConfiguration(
                        "Database Server",
                        "database.example.com",
                        0,
                        "database-admin",
                        credentialReference,
                        FINGERPRINT
                )
        );

        assertAll(
                () -> assertSame(originalDisplayName, host.displayName()),
                () -> assertSame(originalTarget, host.connectionTarget())
        );
    }

    @Test
    void shouldCompareHostsByIdentity() {
        HostId sharedId = HostId.newId();
        Host first = reconstitute(sharedId, "First Name");
        Host second = reconstitute(sharedId, "Second Name");
        Host different = createHost();

        assertAll(
                () -> assertEquals(first, second),
                () -> assertEquals(first.hashCode(), second.hashCode()),
                () -> assertNotEquals(first, different),
                () -> assertNotEquals(first, null),
                () -> assertNotEquals(first, "not a host")
        );
    }

    private Host createHost() {
        return Host.create(
                "Production Server",
                "server.example.com",
                22,
                "deploy",
                credentialReference,
                FINGERPRINT
        );
    }

    private Host reconstitute(HostId hostId, String displayName) {
        return Host.reconstitute(
                hostId,
                displayName,
                "server.example.com",
                22,
                "deploy",
                credentialReference,
                FINGERPRINT
        );
    }
}
