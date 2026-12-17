package com.lavyoung.ai.linkssh.host.internal.domain;

import com.lavyoung.ai.linkssh.host.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 验证离线配置、独立凭据关联、信任归属及编辑失败原子性。 */
class HostTest {
    private final SshEndpoint endpoint = new SshEndpoint("server.example.com", 22, "deploy");
    private final SshHostKeyFingerprint fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
    private final CredentialReference reference = new CredentialReference(java.util.UUID.randomUUID());

    @Test
    void shouldCreateOfflineWithoutGrantingTrustOrCredential() {
        Host host = Host.create("  开发主机  ", endpoint);
        assertEquals("开发主机", host.displayName().value());
        assertNotNull(host.id());
        assertTrue(host.credentialReference().isEmpty());
        assertTrue(host.hostKeyTrust().isEmpty());
        assertTrue(host.connectionTargetIfReady().isEmpty());
    }

    @Test
    void shouldRequireBothCredentialAndTrustBeforeProducingTarget() {
        Host host = Host.create("Host", endpoint);
        host.associateCredential(reference);
        assertTrue(host.connectionTargetIfReady().isEmpty());
        host.trustHostKey(trust(endpoint));
        var target = host.connectionTargetIfReady().orElseThrow();
        assertEquals(host.id(), target.hostId());
        assertEquals(reference, target.credentialReference());
        assertEquals(fingerprint, target.expectedHostKeyFingerprint());
        host.removeCredentialAssociation();
        assertTrue(host.connectionTargetIfReady().isEmpty());
        assertTrue(host.hostKeyTrust().isPresent());
        host.associateCredential(reference);
        host.clearHostKeyTrust();
        assertTrue(host.connectionTargetIfReady().isEmpty());
        assertTrue(host.credentialReference().isPresent());
    }

    @Test
    void shouldPreserveTrustForNameAndUsernameChanges() {
        Host host = complete();
        var trusted = host.hostKeyTrust().orElseThrow();
        host.updateConfiguration("新名称", new SshEndpoint(" server.example.com ", 22, "root"));
        assertSame(trusted, host.hostKeyTrust().orElseThrow());
        assertEquals("root", host.connectionTargetIfReady().orElseThrow().username());
        assertEquals(reference, host.credentialReference().orElseThrow());
    }

    @Test
    void shouldClearTrustOnAddressOrPortChangeWithoutChangingIdentity() {
        for (var changed : new SshEndpoint[] {
            new SshEndpoint("other.example.com", 22, "deploy"),
            new SshEndpoint("server.example.com", 2222, "deploy")
        }) {
            Host host = complete();
            var id = host.id();
            host.updateConfiguration("Changed", changed);
            assertEquals(id, host.id());
            assertTrue(host.hostKeyTrust().isEmpty());
            assertTrue(host.connectionTargetIfReady().isEmpty());
            assertEquals(reference, host.credentialReference().orElseThrow());
        }
    }

    @Test
    void shouldRejectForeignTrustAndPreserveExistingState() {
        Host host = complete();
        var original = host.hostKeyTrust();
        assertThrows(IllegalArgumentException.class,
            () -> host.trustHostKey(trust(new SshEndpoint("other.example.com", 22, "root"))));
        assertEquals(original, host.hostKeyTrust());
        assertThrows(IllegalArgumentException.class,
            () -> Host.reconstitute(host.id(), "Bad", endpoint, reference,
                trust(new SshEndpoint("other.example.com", 22, "root"))));
    }

    @Test
    void shouldRejectInvalidEditAtomicallyAndRejectNullAssociations() {
        Host host = complete();
        var original = host.connectionTargetIfReady();
        assertThrows(IllegalArgumentException.class,
            () -> host.updateConfiguration(" ", new SshEndpoint("other.example.com", 22, "root")));
        assertThrows(NullPointerException.class, () -> host.updateConfiguration("Changed", null));
        assertThrows(NullPointerException.class, () -> host.associateCredential(null));
        assertThrows(NullPointerException.class, () -> host.trustHostKey(null));
        assertEquals("Host", host.displayName().value());
        assertEquals(original, host.connectionTargetIfReady());
    }

    @Test
    void shouldReconstituteAndCompareByStableIdentity() {
        var id = HostId.newId();
        var first = Host.reconstitute(id, "First", endpoint, null, null);
        var second = Host.reconstitute(id, "Second", endpoint, reference, trust(endpoint));
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, Host.create("First", endpoint));
        assertNotEquals(first, null);
        assertNotEquals(first, "host");
    }

    private HostKeyTrust trust(SshEndpoint target) {
        return HostKeyTrust.confirmedFor(target, "ssh-ed25519", fingerprint);
    }

    private Host complete() {
        return Host.reconstitute(HostId.newId(), "Host", endpoint, reference, trust(endpoint));
    }
}
