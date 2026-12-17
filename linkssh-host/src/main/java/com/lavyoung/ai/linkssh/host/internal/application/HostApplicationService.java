package com.lavyoung.ai.linkssh.host.internal.application;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.internal.application.port.outbound.HostRepository;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import com.lavyoung.ai.linkssh.host.internal.domain.HostKeyTrust;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 编排主机配置、凭据关联、信任保存与连接准备查询。
 *
 * <p>通过 Repository 读写聚合，不访问凭据正文，
 * 不建立 SSH 连接。短期确认记录由调用方验证和消费。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class HostApplicationService implements HostManagement {

    /**
     * 主机聚合持久化端口。
     */
    @NonNull
    private final HostRepository hostRepository;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public HostId create(CreateCommand command) {
        Objects.requireNonNull(command, "Create command must not be null");

        Host host = Host.create(command.displayName(), command.endpoint());
        hostRepository.save(host);
        return host.id();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public boolean update(UpdateCommand command) {
        Objects.requireNonNull(command, "Update command must not be null");
        Objects.requireNonNull(command.hostId(), "Host id must not be null");

        Optional<Host> existing = hostRepository.findById(command.hostId());
        if (existing.isEmpty()) {
            return false;
        }

        Host host = existing.orElseThrow();
        host.updateConfiguration(command.displayName(), command.endpoint());
        hostRepository.save(host);
        return true;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public CredentialAssociationResult associateCredential(AssociateCredentialCommand command) {
        Objects.requireNonNull(command, "Associate credential command must not be null");

        Optional<Host> existing = hostRepository.findById(command.hostId());
        if (existing.isEmpty()) {
            return CredentialAssociationResult.HOST_NOT_FOUND;
        }

        Host host = existing.orElseThrow();
        if (!host.endpoint().equals(command.expectedEndpoint())) {
            return CredentialAssociationResult.ENDPOINT_CHANGED;
        }

        Optional<CredentialReference> current = host.credentialReference();
        if (current.isPresent()) {
            return current.orElseThrow().equals(command.credentialReference()) ?
                CredentialAssociationResult.ASSOCIATED : CredentialAssociationResult.CREDENTIAL_ALREADY_CONFIGURED;
        }

        host.associateCredential(command.credentialReference());
        hostRepository.save(host);
        return CredentialAssociationResult.ASSOCIATED;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public HostKeyConfirmationResult confirmHostKey(ConfirmHostKeyCommand command) {
        Objects.requireNonNull(command, "Confirm host key command must not be null");

        Optional<Host> existing = hostRepository.findById(command.hostId());
        if (existing.isEmpty()) {
            return HostKeyConfirmationResult.HOST_NOT_FOUND;
        }

        Host host = existing.orElseThrow();
        if (!host.endpoint().equals(command.expectedEndpoint())) {
            return HostKeyConfirmationResult.ENDPOINT_CHANGED;
        }

        HostKeyTrust confirmed = HostKeyTrust.confirmedFor(command.expectedEndpoint(),
            command.keyAlgorithm(), command.fingerprint());

        Optional<HostKeyTrust> current = host.hostKeyTrust();
        if (current.isPresent()) {
            return current.orElseThrow().equals(confirmed) ?
                HostKeyConfirmationResult.CONFIRMED : HostKeyConfirmationResult.HOST_KEY_CONFLICT;
        }

        host.trustHostKey(confirmed);
        hostRepository.save(host);
        return HostKeyConfirmationResult.CONFIRMED;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public boolean delete(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");
        return hostRepository.deleteById(hostId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<Details> findById(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");
        return hostRepository.findById(hostId).map(this::toDetails);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Details> findAll() {
        return hostRepository.findAll().stream().map(this::toDetails).toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<ConnectionPreparation> prepareConnection(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");
        return hostRepository.findById(hostId).map(this::toPreparation);
    }

    private Details toDetails(Host host) {
        return new Details(host.id(), host.displayName().value(),
            host.endpoint(), host.credentialReference().isPresent(), host.hostKeyTrust().isPresent());
    }

    private ConnectionPreparation toPreparation(Host host) {
        Optional<SshConnectionTarget> target = host.connectionTargetIfReady();
        if (target.isPresent()) {
            return new Ready(target.orElseThrow());
        }

        return new Pending(host.credentialReference().isEmpty(), host.hostKeyTrust().isEmpty());
    }
}
