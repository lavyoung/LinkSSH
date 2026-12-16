package com.lavyoung.ai.linkssh.host.internal.application;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import com.lavyoung.ai.linkssh.host.internal.application.port.outbound.HostRepository;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 {@link HostApplicationService} 对主机创建、修改和查询的应用编排。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class HostApplicationServiceTest {

    private static final SshHostKeyFingerprint FINGERPRINT = new SshHostKeyFingerprint(
            "SHA256:AbCdEf0123456789012345678901234567890123456"
    );

    private final CredentialReference credentialReference =
            new CredentialReference(UUID.randomUUID());

    @Test
    void shouldRejectNullRepository() {
        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> new HostApplicationService(null)
        );

        assertEquals("Host repository must not be null", exception.getMessage());
    }

    @Test
    void shouldCreateAndSaveHost() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);

        HostId createdHostId = service.create(createCommand());

        Host savedHost = repository.findById(createdHostId).orElseThrow();
        assertAll(
                () -> assertNotNull(createdHostId),
                () -> assertSame(createdHostId, savedHost.id()),
                () -> assertEquals("Production Server", savedHost.displayName().value()),
                () -> assertEquals("server.example.com", savedHost.connectionTarget().hostname()),
                () -> assertEquals(22, savedHost.connectionTarget().port()),
                () -> assertEquals("deploy", savedHost.connectionTarget().username()),
                () -> assertSame(
                        credentialReference,
                        savedHost.connectionTarget().credentialReference()
                ),
                () -> assertSame(
                        FINGERPRINT,
                        savedHost.connectionTarget().expectedHostKeyFingerprint()
                ),
                () -> assertEquals(1, repository.saveCount())
        );
    }

    @Test
    void shouldRejectNullCreateCommandWithoutSaving() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);

        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> service.create(null)
        );

        assertAll(
                () -> assertEquals(
                        "Create host command must not be null",
                        exception.getMessage()
                ),
                () -> assertEquals(0, repository.saveCount())
        );
    }

    @Test
    void shouldNotSaveCreateCommandWhenDomainValidationFails() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);
        HostManagement.CreateCommand command = new HostManagement.CreateCommand(
                "Production Server",
                "server.example.com",
                0,
                "deploy",
                credentialReference,
                FINGERPRINT
        );

        assertThrows(IllegalArgumentException.class, () -> service.create(command));

        assertEquals(0, repository.saveCount());
    }

    @Test
    void shouldUpdateAndSaveExistingHost() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        Host originalHost = createHost("Production Server");
        repository.seed(originalHost);
        HostApplicationService service = new HostApplicationService(repository);
        CredentialReference newCredentialReference =
                new CredentialReference(UUID.randomUUID());
        SshHostKeyFingerprint newFingerprint = new SshHostKeyFingerprint(
                "SHA256:ZbCdEf0123456789012345678901234567890123456"
        );
        HostManagement.UpdateCommand command = new HostManagement.UpdateCommand(
                originalHost.id(),
                "  Database Server  ",
                "  database.example.com  ",
                2222,
                "  database-admin  ",
                newCredentialReference,
                newFingerprint
        );

        boolean updated = service.update(command);

        Host savedHost = repository.findById(originalHost.id()).orElseThrow();
        assertAll(
                () -> assertTrue(updated),
                () -> assertSame(originalHost, savedHost),
                () -> assertEquals("Database Server", savedHost.displayName().value()),
                () -> assertEquals("database.example.com", savedHost.connectionTarget().hostname()),
                () -> assertEquals(2222, savedHost.connectionTarget().port()),
                () -> assertEquals("database-admin", savedHost.connectionTarget().username()),
                () -> assertSame(
                        newCredentialReference,
                        savedHost.connectionTarget().credentialReference()
                ),
                () -> assertSame(
                        newFingerprint,
                        savedHost.connectionTarget().expectedHostKeyFingerprint()
                ),
                () -> assertEquals(1, repository.saveCount())
        );
    }

    @Test
    void shouldReturnFalseWithoutSavingWhenUpdatedHostDoesNotExist() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);
        HostManagement.UpdateCommand command = updateCommand(HostId.newId(), 22);

        boolean updated = service.update(command);

        assertAll(
                () -> assertFalse(updated),
                () -> assertEquals(0, repository.saveCount()),
                () -> assertEquals(1, repository.findByIdCount())
        );
    }

    @Test
    void shouldKeepExistingHostAndNotSaveWhenUpdateValidationFails() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        Host originalHost = createHost("Production Server");
        repository.seed(originalHost);
        HostApplicationService service = new HostApplicationService(repository);
        HostManagement.UpdateCommand command = updateCommand(originalHost.id(), 0);

        assertThrows(IllegalArgumentException.class, () -> service.update(command));

        assertAll(
                () -> assertEquals("Production Server", originalHost.displayName().value()),
                () -> assertEquals("server.example.com", originalHost.connectionTarget().hostname()),
                () -> assertEquals(22, originalHost.connectionTarget().port()),
                () -> assertEquals(0, repository.saveCount())
        );
    }

    @Test
    void shouldRejectNullUpdateCommandWithoutQueryingRepository() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);

        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> service.update(null)
        );

        assertAll(
                () -> assertEquals(
                        "Update host command must not be null",
                        exception.getMessage()
                ),
                () -> assertEquals(0, repository.findByIdCount()),
                () -> assertEquals(0, repository.saveCount())
        );
    }

    @Test
    void shouldRejectNullUpdateHostIdWithoutQueryingRepository() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);
        HostManagement.UpdateCommand command = updateCommand(null, 22);

        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> service.update(command)
        );

        assertAll(
                () -> assertEquals("Host id must not be null", exception.getMessage()),
                () -> assertEquals(0, repository.findByIdCount()),
                () -> assertEquals(0, repository.saveCount())
        );
    }

    @Test
    void shouldFindAndMapHostDetails() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        Host host = createHost("Production Server");
        repository.seed(host);
        HostApplicationService service = new HostApplicationService(repository);

        Optional<HostManagement.Details> result = service.findById(host.id());

        assertTrue(result.isPresent());
        assertDetails(result.orElseThrow(), host.id(), "Production Server");
    }

    @Test
    void shouldReturnEmptyWhenHostDoesNotExist() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);

        Optional<HostManagement.Details> result = service.findById(HostId.newId());

        assertAll(
                () -> assertTrue(result.isEmpty()),
                () -> assertEquals(1, repository.findByIdCount())
        );
    }

    @Test
    void shouldRejectNullFindHostIdWithoutQueryingRepository() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);

        NullPointerException exception = assertThrows(
                NullPointerException.class,
                () -> service.findById(null)
        );

        assertAll(
                () -> assertEquals("Host id must not be null", exception.getMessage()),
                () -> assertEquals(0, repository.findByIdCount())
        );
    }

    @Test
    void shouldFindAllHostsAsImmutableDetails() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        Host first = createHost("First Server");
        Host second = createHost("Second Server");
        repository.seed(first);
        repository.seed(second);
        HostApplicationService service = new HostApplicationService(repository);

        List<HostManagement.Details> result = service.findAll();

        assertAll(
                () -> assertEquals(2, result.size()),
                () -> assertDetails(result.get(0), first.id(), "First Server"),
                () -> assertDetails(result.get(1), second.id(), "Second Server"),
                () -> assertThrows(
                        UnsupportedOperationException.class,
                        () -> result.add(result.getFirst())
                ),
                () -> assertEquals(1, repository.findAllCount())
        );
    }

    @Test
    void shouldReturnEmptyListWhenNoHostsExist() {
        InMemoryHostRepository repository = new InMemoryHostRepository();
        HostApplicationService service = new HostApplicationService(repository);

        List<HostManagement.Details> result = service.findAll();

        assertAll(
                () -> assertTrue(result.isEmpty()),
                () -> assertEquals(1, repository.findAllCount())
        );
    }

    @Test
    void shouldDeleteOnlySelectedHostAndAllowRepeatedDeletion() {
        var repository = new InMemoryHostRepository();
        var service = new HostApplicationService(repository);
        Host first = createHost("First Server");
        Host second = createHost("Second Server");
        repository.seed(first);
        repository.seed(second);

        assertTrue(service.delete(first.id()));
        assertTrue(service.findById(first.id()).isEmpty());
        assertFalse(service.delete(first.id()));
        assertTrue(service.findById(second.id()).isPresent());
        assertEquals(1, service.findAll().size());
    }

    @Test
    void shouldReturnFalseWhenDeletingUnknownHost() {
        var service = new HostApplicationService(new InMemoryHostRepository());
        assertFalse(service.delete(HostId.newId()));
    }

    @Test
    void shouldRejectNullDeleteIdAndPreserveExistingHost() {
        var repository = new InMemoryHostRepository();
        Host host = createHost("Existing Server");
        repository.seed(host);
        var service = new HostApplicationService(repository);

        assertThrows(NullPointerException.class, () -> service.delete(null));
        assertTrue(service.findById(host.id()).isPresent());
    }

    private HostManagement.CreateCommand createCommand() {
        return new HostManagement.CreateCommand(
                "  Production Server  ",
                "  server.example.com  ",
                22,
                "  deploy  ",
                credentialReference,
                FINGERPRINT
        );
    }

    private HostManagement.UpdateCommand updateCommand(HostId hostId, int port) {
        return new HostManagement.UpdateCommand(
                hostId,
                "Database Server",
                "database.example.com",
                port,
                "database-admin",
                credentialReference,
                FINGERPRINT
        );
    }

    private Host createHost(String displayName) {
        return Host.create(
                displayName,
                "server.example.com",
                22,
                "deploy",
                credentialReference,
                FINGERPRINT
        );
    }

    private void assertDetails(
            HostManagement.Details details,
            HostId expectedHostId,
            String expectedDisplayName
    ) {
        assertAll(
                () -> assertSame(expectedHostId, details.hostId()),
                () -> assertEquals(expectedDisplayName, details.displayName()),
                () -> assertEquals("server.example.com", details.hostname()),
                () -> assertEquals(22, details.port()),
                () -> assertEquals("deploy", details.username()),
                () -> assertSame(credentialReference, details.credentialReference()),
                () -> assertSame(FINGERPRINT, details.expectedHostKeyFingerprint())
        );
    }

    private static final class InMemoryHostRepository implements HostRepository {

        private final Map<HostId, Host> hosts = new LinkedHashMap<>();
        private int saveCount;
        private int findByIdCount;
        private int findAllCount;

        @Override
        public boolean deleteById(HostId hostId) {
            return hosts.remove(Objects.requireNonNull(hostId)) != null;
        }

        @Override
        public void save(Host host) {
            Host requiredHost = Objects.requireNonNull(host);
            hosts.put(requiredHost.id(), requiredHost);
            saveCount++;
        }

        @Override
        public Optional<Host> findById(HostId hostId) {
            findByIdCount++;
            return Optional.ofNullable(hosts.get(Objects.requireNonNull(hostId)));
        }

        @Override
        public List<Host> findAll() {
            findAllCount++;
            return List.copyOf(hosts.values());
        }

        private void seed(Host host) {
            Host requiredHost = Objects.requireNonNull(host);
            hosts.put(requiredHost.id(), requiredHost);
        }

        private int saveCount() {
            return saveCount;
        }

        private int findByIdCount() {
            return findByIdCount;
        }

        private int findAllCount() {
            return findAllCount;
        }
    }
}
