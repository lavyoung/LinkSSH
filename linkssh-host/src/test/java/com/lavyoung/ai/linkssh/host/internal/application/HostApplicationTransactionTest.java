package com.lavyoung.ai.linkssh.host.internal.application;

import com.lavyoung.ai.linkssh.host.*;
import com.lavyoung.ai.linkssh.host.internal.application.port.outbound.HostRepository;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import com.lavyoung.ai.linkssh.host.internal.domain.HostKeyTrust;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 {@link HostApplicationService} 通过 Spring 代理建立应用事务边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class HostApplicationTransactionTest {

    private static final SshHostKeyFingerprint FINGERPRINT = new SshHostKeyFingerprint(
        "SHA256:AbCdEf0123456789012345678901234567890123456"
    );

    private final AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TransactionTestConfiguration.class);

    @AfterEach
    void closeContext() {
        context.close();
    }

    @Test
    void shouldOpenWriteTransactionWhenCreatingHost() {
        HostManagement hostManagement = context.getBean(HostManagement.class);
        RecordingHostRepository repository = context.getBean(RecordingHostRepository.class);
        RecordingTransactionManager transactionManager =
            context.getBean(RecordingTransactionManager.class);

        hostManagement.create(createCommand());

        assertAll(
            () -> assertTrue(repository.transactionActiveOnSave()),
            () -> assertFalse(repository.transactionReadOnlyOnSave()),
            () -> assertEquals(1, transactionManager.commitCount()),
            () -> assertEquals(0, transactionManager.rollbackCount())
        );
    }

    @Test
    void shouldOpenReadOnlyTransactionWhenFindingHost() {
        HostManagement hostManagement = context.getBean(HostManagement.class);
        RecordingHostRepository repository = context.getBean(RecordingHostRepository.class);
        RecordingTransactionManager transactionManager =
            context.getBean(RecordingTransactionManager.class);
        Host host = createHost();
        repository.seed(host);

        Optional<HostManagement.Details> result = hostManagement.findById(host.id());

        assertAll(
            () -> assertTrue(result.isPresent()),
            () -> assertTrue(repository.transactionActiveOnFind()),
            () -> assertTrue(repository.transactionReadOnlyOnFind()),
            () -> assertEquals(1, transactionManager.commitCount()),
            () -> assertEquals(0, transactionManager.rollbackCount())
        );
    }

    @Test
    void shouldRollBackWriteTransactionWhenRepositoryFails() {
        HostManagement hostManagement = context.getBean(HostManagement.class);
        RecordingHostRepository repository = context.getBean(RecordingHostRepository.class);
        RecordingTransactionManager transactionManager =
            context.getBean(RecordingTransactionManager.class);
        repository.failOnSave();

        IllegalStateException exception = assertThrows(
            IllegalStateException.class,
            () -> hostManagement.create(createCommand())
        );

        assertAll(
            () -> assertEquals("Simulated persistence failure", exception.getMessage()),
            () -> assertTrue(repository.transactionActiveOnSave()),
            () -> assertEquals(0, transactionManager.commitCount()),
            () -> assertEquals(1, transactionManager.rollbackCount())
        );
    }

    @Test
    void shouldOpenWriteTransactionAndCommitWhenDeletingHost() {
        HostManagement service = context.getBean(HostManagement.class);
        var repository = context.getBean(RecordingHostRepository.class);
        var transactions = context.getBean(RecordingTransactionManager.class);
        Host host = createHost();
        repository.seed(host);

        assertTrue(service.delete(host.id()));
        assertTrue(repository.transactionActiveOnDelete);
        assertFalse(repository.transactionReadOnlyOnDelete);
        assertEquals(1, transactions.commitCount());
        assertEquals(0, transactions.rollbackCount());
        assertTrue(repository.findById(host.id()).isEmpty());
    }

    @Test
    void shouldPropagateDeleteFailureAndRequestRollback() {
        HostManagement service = context.getBean(HostManagement.class);
        var repository = context.getBean(RecordingHostRepository.class);
        var transactions = context.getBean(RecordingTransactionManager.class);
        Host host = createHost();
        repository.seed(host);
        var failure = new IllegalStateException("Simulated deletion failure");
        repository.deleteFailure = failure;

        assertEquals(failure, assertThrows(IllegalStateException.class, () -> service.delete(host.id())));
        assertTrue(repository.transactionActiveOnDelete);
        assertFalse(repository.transactionReadOnlyOnDelete);
        assertEquals(0, transactions.commitCount());
        assertEquals(1, transactions.rollbackCount());
        assertTrue(repository.findById(host.id()).isPresent());
    }

    @Test
    void shouldAssociateWithinWriteTransactionAndCommit() {
        var service = context.getBean(HostManagement.class);
        var repository = context.getBean(RecordingHostRepository.class);
        var transactions = context.getBean(RecordingTransactionManager.class);
        var endpoint = new SshEndpoint("host.invalid", 22, "deploy");
        var host = Host.create("Host", endpoint);
        repository.seed(host);
        var reference = new CredentialReference(UUID.randomUUID());
        assertEquals(HostManagement.CredentialAssociationResult.ASSOCIATED,
            service.associateCredential(new HostManagement.AssociateCredentialCommand(host.id(), endpoint, reference)));
        assertTrue(repository.transactionActiveOnFind());
        assertFalse(repository.transactionReadOnlyOnFind());
        assertTrue(repository.transactionActiveOnSave());
        assertFalse(repository.transactionReadOnlyOnSave());
        assertEquals(1, transactions.commitCount());
        assertEquals(0, transactions.rollbackCount());
    }

    @Test
    void shouldRequestRollbackWhenAssociationSaveFails() {
        var service = context.getBean(HostManagement.class);
        var repository = context.getBean(RecordingHostRepository.class);
        var transactions = context.getBean(RecordingTransactionManager.class);
        var endpoint = new SshEndpoint("host.invalid", 22, "deploy");
        var host = Host.create("Host", endpoint);
        repository.seed(host);
        repository.failOnSave();
        assertThrows(IllegalStateException.class, () -> service.associateCredential(
            new HostManagement.AssociateCredentialCommand(host.id(), endpoint,
                new CredentialReference(UUID.randomUUID()))));
        assertEquals(0, transactions.commitCount());
        assertEquals(1, transactions.rollbackCount());
    }

    @Test
    void shouldConfirmHostKeyWithinWriteTransactionAndCommit() {
        var service = context.getBean(HostManagement.class);
        var repository = context.getBean(RecordingHostRepository.class);
        var transactions = context.getBean(RecordingTransactionManager.class);
        var endpoint = new SshEndpoint("host.invalid", 22, "deploy");
        var host = Host.create("Host", endpoint);
        repository.seed(host);
        assertEquals(HostManagement.HostKeyConfirmationResult.CONFIRMED,
            service.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
                host.id(), endpoint, "ssh-ed25519", FINGERPRINT)));
        assertTrue(repository.transactionActiveOnFind());
        assertFalse(repository.transactionReadOnlyOnFind());
        assertTrue(repository.transactionActiveOnSave());
        assertFalse(repository.transactionReadOnlyOnSave());
        assertEquals(1, transactions.commitCount());
        assertEquals(0, transactions.rollbackCount());
    }

    @Test
    void shouldRequestRollbackWhenHostKeyConfirmationSaveFails() {
        var service = context.getBean(HostManagement.class);
        var repository = context.getBean(RecordingHostRepository.class);
        var transactions = context.getBean(RecordingTransactionManager.class);
        var endpoint = new SshEndpoint("host.invalid", 22, "deploy");
        var host = Host.create("Host", endpoint);
        repository.seed(host);
        repository.failOnSave();
        assertThrows(IllegalStateException.class,
            () -> service.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
                host.id(), endpoint, "ssh-ed25519", FINGERPRINT)));
        assertTrue(repository.transactionActiveOnSave());
        assertFalse(repository.transactionReadOnlyOnSave());
        assertEquals(0, transactions.commitCount());
        assertEquals(1, transactions.rollbackCount());
    }

    private HostManagement.CreateCommand createCommand() {
        return new HostManagement.CreateCommand("Production Server", new SshEndpoint("server.example.com", 22, "deploy"));
    }

    private Host createHost() {
        return Host.reconstitute(com.lavyoung.ai.linkssh.host.HostId.newId(), "Production Server", new SshEndpoint("server.example.com", 22, "deploy"), new CredentialReference(UUID.randomUUID()), HostKeyTrust.confirmedFor(new SshEndpoint("server.example.com", 22, "deploy"), "ssh-ed25519", FINGERPRINT));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TransactionTestConfiguration {

        @Bean
        RecordingHostRepository hostRepository() {
            return new RecordingHostRepository();
        }

        @Bean
        RecordingTransactionManager transactionManager() {
            return new RecordingTransactionManager();
        }

        @Bean
        HostApplicationService hostApplicationService(RecordingHostRepository hostRepository) {
            return new HostApplicationService(hostRepository);
        }
    }

    private static final class RecordingHostRepository implements HostRepository {

        private final Map<HostId, Host> hosts = new LinkedHashMap<>();
        private boolean transactionActiveOnSave;
        private boolean transactionReadOnlyOnSave;
        private boolean transactionActiveOnFind;
        private boolean transactionReadOnlyOnFind;
        private boolean failOnSave;
        private boolean transactionActiveOnDelete;
        private boolean transactionReadOnlyOnDelete;
        private RuntimeException deleteFailure;

        @Override
        public boolean deleteById(HostId hostId) {
            transactionActiveOnDelete = TransactionSynchronizationManager.isActualTransactionActive();
            transactionReadOnlyOnDelete = TransactionSynchronizationManager.isCurrentTransactionReadOnly();
            if (deleteFailure != null) {
                throw deleteFailure;
            }
            return hosts.remove(java.util.Objects.requireNonNull(hostId)) != null;
        }

        @Override
        public void save(Host host) {
            transactionActiveOnSave =
                TransactionSynchronizationManager.isActualTransactionActive();
            transactionReadOnlyOnSave =
                TransactionSynchronizationManager.isCurrentTransactionReadOnly();
            if (failOnSave) {
                throw new IllegalStateException("Simulated persistence failure");
            }
            hosts.put(host.id(), host);
        }

        @Override
        public Optional<Host> findById(HostId hostId) {
            transactionActiveOnFind =
                TransactionSynchronizationManager.isActualTransactionActive();
            transactionReadOnlyOnFind =
                TransactionSynchronizationManager.isCurrentTransactionReadOnly();
            return Optional.ofNullable(hosts.get(hostId));
        }

        @Override
        public List<Host> findAll() {
            return List.copyOf(hosts.values());
        }

        private void seed(Host host) {
            hosts.put(host.id(), host);
        }

        private void failOnSave() {
            failOnSave = true;
        }

        private boolean transactionActiveOnSave() {
            return transactionActiveOnSave;
        }

        private boolean transactionReadOnlyOnSave() {
            return transactionReadOnlyOnSave;
        }

        private boolean transactionActiveOnFind() {
            return transactionActiveOnFind;
        }

        private boolean transactionReadOnlyOnFind() {
            return transactionReadOnlyOnFind;
        }
    }

    private static final class RecordingTransactionManager
        extends AbstractPlatformTransactionManager {

        private int commitCount;
        private int rollbackCount;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commitCount++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbackCount++;
        }

        private int commitCount() {
            return commitCount;
        }

        private int rollbackCount() {
            return rollbackCount;
        }
    }
}
