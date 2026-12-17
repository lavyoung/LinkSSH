package com.lavyoung.ai.linkssh.host.internal.domain;

import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证主机信任绑定目标地址，以及参数校验和值语义。 */
class HostKeyTrustTest {

    private static final SshHostKeyFingerprint FINGERPRINT =
        new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));

    private final SshEndpoint endpoint = new SshEndpoint("server.example.com", 22, "deploy");

    @Test
    void shouldBindAddressAndPortWithoutBindingLoginUser() {
        HostKeyTrust trust = HostKeyTrust.confirmedFor(endpoint, "ssh-ed25519", FINGERPRINT);

        assertAll(
            () -> assertTrue(trust.appliesTo(new SshEndpoint(" server.example.com ", 22, "root"))),
            () -> assertFalse(trust.appliesTo(new SshEndpoint("other.example.com", 22, "deploy"))),
            () -> assertFalse(trust.appliesTo(new SshEndpoint("server.example.com", 2222, "deploy")))
        );
    }

    @Test
    void shouldNormalizeKeyAlgorithmAndCompareByTrustedKey() {
        HostKeyTrust trust = HostKeyTrust.confirmedFor(endpoint, " ssh-ed25519 ", FINGERPRINT);
        HostKeyTrust same = HostKeyTrust.confirmedFor(
            new SshEndpoint("server.example.com", 22, "root"), "ssh-ed25519", FINGERPRINT
        );

        assertAll(
            () -> assertEquals(trust, same),
            () -> assertEquals(trust.hashCode(), same.hashCode()),
            () -> assertNotEquals(trust, HostKeyTrust.confirmedFor(endpoint, "ssh-rsa", FINGERPRINT)),
            () -> assertNotEquals(trust, HostKeyTrust.confirmedFor(
                endpoint, "ssh-ed25519", new SshHostKeyFingerprint("SHA256:" + "B".repeat(43))
            ))
        );
    }

    @Test
    void shouldRejectMissingOrBlankConfirmationData() {
        assertAll(
            () -> assertThrows(NullPointerException.class,
                () -> HostKeyTrust.confirmedFor(null, "ssh-ed25519", FINGERPRINT)),
            () -> assertThrows(NullPointerException.class,
                () -> HostKeyTrust.confirmedFor(endpoint, null, FINGERPRINT)),
            () -> assertThrows(NullPointerException.class,
                () -> HostKeyTrust.confirmedFor(endpoint, "ssh-ed25519", null)),
            () -> assertThrows(IllegalArgumentException.class,
                () -> HostKeyTrust.confirmedFor(endpoint, "  ", FINGERPRINT)),
            () -> assertThrows(NullPointerException.class,
                () -> HostKeyTrust.confirmedFor(endpoint, "ssh-ed25519", FINGERPRINT).appliesTo(null))
        );
    }
}
