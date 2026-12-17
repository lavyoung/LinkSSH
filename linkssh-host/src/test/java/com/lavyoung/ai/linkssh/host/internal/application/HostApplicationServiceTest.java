package com.lavyoung.ai.linkssh.host.internal.application;

import com.lavyoung.ai.linkssh.host.*;
import com.lavyoung.ai.linkssh.host.internal.application.port.outbound.HostRepository;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import com.lavyoung.ai.linkssh.host.internal.domain.HostKeyTrust;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 验证配置管理与连接准备快照，不访问网络或凭据正文。 */
class HostApplicationServiceTest {
    private final MemoryRepository repository = new MemoryRepository();
    private final HostApplicationService service = new HostApplicationService(repository);
    private final SshEndpoint endpoint = new SshEndpoint("server.example.com", 22, "deploy");

    @Test
    void shouldCreateAndQueryOfflineConfiguration() {
        var id = service.create(new HostManagement.CreateCommand(" 开发主机 ", endpoint));
        var details = service.findById(id).orElseThrow();
        assertEquals("开发主机", details.displayName());
        assertEquals(endpoint, details.endpoint());
        assertFalse(details.credentialConfigured());
        assertFalse(details.hostKeyTrusted());
        assertEquals(new HostManagement.Pending(true, true), service.prepareConnection(id).orElseThrow());
        assertThrows(UnsupportedOperationException.class, () -> service.findAll().clear());
    }

    @Test
    void shouldDistinguishMissingHostAndEachPreparationStateFromOneRead() {
        assertTrue(service.prepareConnection(HostId.newId()).isEmpty());
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        Host host = repository.hosts.get(id);
        host.associateCredential(new CredentialReference(UUID.randomUUID()));
        assertEquals(new HostManagement.Pending(false, true), service.prepareConnection(id).orElseThrow());
        host.trustHostKey(HostKeyTrust.confirmedFor(endpoint, "ssh-ed25519",
            new SshHostKeyFingerprint("SHA256:" + "A".repeat(43))));
        int reads = repository.reads;
        var ready = assertInstanceOf(HostManagement.Ready.class, service.prepareConnection(id).orElseThrow());
        assertEquals(reads + 1, repository.reads);
        assertEquals(host.connectionTargetIfReady().orElseThrow(), ready.target());
        host.removeCredentialAssociation();
        assertEquals(new HostManagement.Pending(true, false), service.prepareConnection(id).orElseThrow());
    }

    @Test
    void shouldUpdateWithoutGrantingTrustAndDeleteIdempotently() {
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        assertTrue(service.update(new HostManagement.UpdateCommand(id, "New", endpoint)));
        assertEquals("New", service.findById(id).orElseThrow().displayName());
        assertTrue(service.delete(id));
        assertFalse(service.delete(id));
        assertFalse(service.update(new HostManagement.UpdateCommand(id, "Missing", endpoint)));
        assertTrue(service.findAll().isEmpty());
    }

    @Test
    void shouldRejectInvalidParametersBeforeWriting() {
        assertThrows(NullPointerException.class, () -> new HostApplicationService(null));
        assertThrows(NullPointerException.class, () -> service.create(null));
        assertThrows(NullPointerException.class, () -> service.update(null));
        assertThrows(NullPointerException.class, () -> service.findById(null));
        assertThrows(NullPointerException.class, () -> service.prepareConnection(null));
        assertThrows(NullPointerException.class, () -> service.delete(null));
        assertThrows(IllegalArgumentException.class,
            () -> service.create(new HostManagement.CreateCommand(" ", endpoint)));
        assertEquals(0, repository.saves);
        assertThrows(IllegalArgumentException.class, () -> new HostManagement.Pending(false, false));
        assertThrows(NullPointerException.class, () -> new HostManagement.Ready(null));
    }

    @Test
    void shouldPreserveRepositoryFailures() {
        var failure = new IllegalStateException("simulated storage failure");
        repository.failure = failure;
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> service.create(new HostManagement.CreateCommand("Host", endpoint))));
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> service.prepareConnection(HostId.newId())));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.delete(HostId.newId())));
    }

    @Test
    void shouldAssociateCredentialOnceWithoutGrantingHostTrust() {
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        var reference = new CredentialReference(UUID.randomUUID());
        var command = new HostManagement.AssociateCredentialCommand(id, endpoint, reference);
        int saves = repository.saves;
        assertEquals(HostManagement.CredentialAssociationResult.ASSOCIATED, service.associateCredential(command));
        assertEquals(reference, repository.hosts.get(id).credentialReference().orElseThrow());
        assertEquals(saves + 1, repository.saves);
        assertTrue(service.findById(id).orElseThrow().credentialConfigured());
        assertFalse(service.findById(id).orElseThrow().hostKeyTrusted());
        assertEquals(HostManagement.CredentialAssociationResult.ASSOCIATED, service.associateCredential(command));
        assertEquals(saves + 1, repository.saves);
    }

    @Test
    void shouldRejectMissingHostAndChangedEndpointWithoutWriting() {
        var reference = new CredentialReference(UUID.randomUUID());
        int saves = repository.saves;
        assertEquals(HostManagement.CredentialAssociationResult.HOST_NOT_FOUND,
            service.associateCredential(new HostManagement.AssociateCredentialCommand(HostId.newId(), endpoint, reference)));
        assertEquals(saves, repository.saves);
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        saves = repository.saves;
        for (var snapshot : new SshEndpoint[] {
            new SshEndpoint("other.invalid", 22, "deploy"),
            new SshEndpoint("server.example.com", 2222, "deploy"),
            new SshEndpoint("server.example.com", 22, "root")
        }) {
            assertEquals(HostManagement.CredentialAssociationResult.ENDPOINT_CHANGED,
                service.associateCredential(new HostManagement.AssociateCredentialCommand(id, snapshot, reference)));
            assertTrue(repository.hosts.get(id).credentialReference().isEmpty());
            assertEquals(saves, repository.saves);
        }
    }

    @Test
    void shouldRejectReplacingAnExistingCredentialButAllowDisplayNameChange() {
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        var reference = new CredentialReference(UUID.randomUUID());
        service.update(new HostManagement.UpdateCommand(id, "Renamed", endpoint));
        assertEquals(HostManagement.CredentialAssociationResult.ASSOCIATED,
            service.associateCredential(new HostManagement.AssociateCredentialCommand(id, endpoint, reference)));
        int saves = repository.saves;
        assertEquals(HostManagement.CredentialAssociationResult.CREDENTIAL_ALREADY_CONFIGURED,
            service.associateCredential(new HostManagement.AssociateCredentialCommand(id, endpoint,
                new CredentialReference(UUID.randomUUID()))));
        assertEquals(reference, repository.hosts.get(id).credentialReference().orElseThrow());
        assertEquals(saves, repository.saves);
    }

    @Test
    void shouldRejectIncompleteAssociationBeforeRepositoryAccess() {
        var id = HostId.newId();
        var reference = new CredentialReference(UUID.randomUUID());
        assertThrows(NullPointerException.class, () -> service.associateCredential(null));
        assertThrows(NullPointerException.class,
            () -> new HostManagement.AssociateCredentialCommand(null, endpoint, reference));
        assertThrows(NullPointerException.class,
            () -> new HostManagement.AssociateCredentialCommand(id, null, reference));
        assertThrows(NullPointerException.class,
            () -> new HostManagement.AssociateCredentialCommand(id, endpoint, null));
        assertEquals(0, repository.reads);
        assertEquals(0, repository.saves);
    }

    @Test
    void shouldPropagateAssociationStorageFailure() {
        var failure = new IllegalStateException("simulated lookup failure");
        repository.failure = failure;
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> service.associateCredential(new HostManagement.AssociateCredentialCommand(
                HostId.newId(), endpoint, new CredentialReference(UUID.randomUUID())))));
    }

    @Test
    void shouldConfirmHostKeyOnceWithoutConfiguringCredential() {
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        var fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
        var command = new HostManagement.ConfirmHostKeyCommand(id, endpoint, " ssh-ed25519 ", fingerprint);
        int saves = repository.saves;
        assertEquals(HostManagement.HostKeyConfirmationResult.CONFIRMED, service.confirmHostKey(command));
        var trust = repository.hosts.get(id).hostKeyTrust().orElseThrow();
        assertEquals("ssh-ed25519", trust.getKeyAlgorithm());
        assertEquals(fingerprint, trust.getFingerprint());
        assertEquals(endpoint.hostname(), trust.getHostname());
        assertEquals(endpoint.port(), trust.getPort());
        assertEquals(new HostManagement.Pending(true, false), service.prepareConnection(id).orElseThrow());
        assertEquals(saves + 1, repository.saves);
        assertEquals(HostManagement.HostKeyConfirmationResult.CONFIRMED, service.confirmHostKey(command));
        assertEquals(saves + 1, repository.saves);
    }

    @Test
    void shouldRejectConfirmationForMissingHostOrChangedEndpoint() {
        var fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
        assertEquals(HostManagement.HostKeyConfirmationResult.HOST_NOT_FOUND,
            service.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
                HostId.newId(), endpoint, "ssh-ed25519", fingerprint)));
        assertEquals(0, repository.saves);
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        int saves = repository.saves;
        for (var snapshot : List.of(new SshEndpoint("other.invalid", 22, "deploy"),
            new SshEndpoint(endpoint.hostname(), 2222, "deploy"),
            new SshEndpoint(endpoint.hostname(), 22, "root"))) {
            assertEquals(HostManagement.HostKeyConfirmationResult.ENDPOINT_CHANGED,
                service.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
                    id, snapshot, "ssh-ed25519", fingerprint)));
            assertTrue(repository.hosts.get(id).hostKeyTrust().isEmpty());
            assertEquals(saves, repository.saves);
        }
    }

    @Test
    void shouldPreserveExistingTrustWhenFingerprintOrAlgorithmConflicts() {
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        var fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
        service.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(id, endpoint, "ssh-ed25519", fingerprint));
        var original = repository.hosts.get(id).hostKeyTrust().orElseThrow();
        int saves = repository.saves;
        for (var command : List.of(
            new HostManagement.ConfirmHostKeyCommand(id, endpoint, "ssh-ed25519",
                new SshHostKeyFingerprint("SHA256:" + "B".repeat(43))),
            new HostManagement.ConfirmHostKeyCommand(id, endpoint, "ssh-rsa", fingerprint))) {
            assertEquals(HostManagement.HostKeyConfirmationResult.HOST_KEY_CONFLICT, service.confirmHostKey(command));
            assertEquals(original, repository.hosts.get(id).hostKeyTrust().orElseThrow());
            assertEquals(saves, repository.saves);
        }
    }

    @Test
    void shouldConfirmAfterRenameAndPreserveAssociatedCredential() {
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        var reference = new CredentialReference(UUID.randomUUID());
        service.associateCredential(new HostManagement.AssociateCredentialCommand(id, endpoint, reference));
        service.update(new HostManagement.UpdateCommand(id, "Renamed", endpoint));
        var fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
        assertEquals(HostManagement.HostKeyConfirmationResult.CONFIRMED,
            service.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(id, endpoint, "ssh-ed25519", fingerprint)));
        var ready = assertInstanceOf(HostManagement.Ready.class, service.prepareConnection(id).orElseThrow());
        assertEquals(reference, ready.target().credentialReference());
        assertEquals("Renamed", service.findById(id).orElseThrow().displayName());
    }

    @Test
    void shouldRejectIncompleteConfirmationBeforeRepositoryAccess() {
        var id = HostId.newId();
        var fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));
        assertThrows(NullPointerException.class, () -> service.confirmHostKey(null));
        assertThrows(NullPointerException.class,
            () -> new HostManagement.ConfirmHostKeyCommand(null, endpoint, "ssh-ed25519", fingerprint));
        assertThrows(NullPointerException.class,
            () -> new HostManagement.ConfirmHostKeyCommand(id, null, "ssh-ed25519", fingerprint));
        assertThrows(NullPointerException.class,
            () -> new HostManagement.ConfirmHostKeyCommand(id, endpoint, null, fingerprint));
        assertThrows(NullPointerException.class,
            () -> new HostManagement.ConfirmHostKeyCommand(id, endpoint, "ssh-ed25519", null));
        assertThrows(IllegalArgumentException.class,
            () -> new HostManagement.ConfirmHostKeyCommand(id, endpoint, " \t ", fingerprint));
        assertEquals(0, repository.reads);
        assertEquals(0, repository.saves);
    }

    @Test
    void shouldPropagateConfirmationLookupAndSaveFailuresWithoutRetry() {
        var id = service.create(new HostManagement.CreateCommand("Host", endpoint));
        var command = new HostManagement.ConfirmHostKeyCommand(id, endpoint, "ssh-ed25519",
            new SshHostKeyFingerprint("SHA256:" + "A".repeat(43)));
        var failure = new IllegalStateException("simulated confirmation persistence failure");
        repository.failure = failure;
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.confirmHostKey(command)));
        repository.failure = null;
        repository.saveFailure = failure;
        int reads = repository.reads;
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.confirmHostKey(command)));
        assertEquals(reads + 1, repository.reads);
    }

    private static final class MemoryRepository implements HostRepository {
        private final Map<HostId, Host> hosts = new LinkedHashMap<>();
        private int saves;
        private int reads;
        private RuntimeException failure;
        private RuntimeException saveFailure;
        private void check() { if (failure != null) throw failure; }
        public void save(Host host) { check(); if (saveFailure != null) throw saveFailure; hosts.put(host.id(), host); saves++; }
        public Optional<Host> findById(HostId id) { check(); reads++; return Optional.ofNullable(hosts.get(id)); }
        public List<Host> findAll() { check(); return List.copyOf(hosts.values()); }
        public boolean deleteById(HostId id) { check(); return hosts.remove(id) != null; }
    }
}
