package com.lavyoung.ai.linkssh.host.internal.application;

import com.lavyoung.ai.linkssh.host.*;
import com.lavyoung.ai.linkssh.host.internal.application.port.outbound.HostRepository;
import com.lavyoung.ai.linkssh.host.internal.domain.*;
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

    private static final class MemoryRepository implements HostRepository {
        private final Map<HostId, Host> hosts = new LinkedHashMap<>();
        private int saves;
        private int reads;
        private RuntimeException failure;
        private void check() { if (failure != null) throw failure; }
        public void save(Host host) { check(); hosts.put(host.id(), host); saves++; }
        public Optional<Host> findById(HostId id) { check(); reads++; return Optional.ofNullable(hosts.get(id)); }
        public List<Host> findAll() { check(); return List.copyOf(hosts.values()); }
        public boolean deleteById(HostId id) { check(); return hosts.remove(id) != null; }
    }
}
