package com.lavyoung.ai.linkssh.host.internal.application;

import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshConnectionTarget;
import com.lavyoung.ai.linkssh.host.internal.application.port.outbound.HostRepository;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 编排主机配置创建、修改、删除和查询的应用服务。
 *
 * <p>这些操作围绕同一 Host 聚合和 Repository 边界，因此由一个内聚应用服务
 * 统一实现。主机配置的业务规则由 {@link Host} 聚合负责，持久化技术由
 * {@link HostRepository} 的基础设施适配器负责。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Service
@Transactional(readOnly = true)
public class HostApplicationService implements HostManagement {

    private final HostRepository hostRepository;

    /**
     * 创建主机管理应用服务。
     *
     * @param hostRepository 主机聚合持久化端口
     * @throws NullPointerException 当持久化端口为 {@code null} 时抛出
     */
    public HostApplicationService(HostRepository hostRepository) {
        this.hostRepository = Objects.requireNonNull(hostRepository, "Host repository must not be null");
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public HostId create(CreateCommand command) {
        Objects.requireNonNull(command, "Create host command must not be null");

        Host host = Host.create(
            command.displayName(),
            command.hostname(),
            command.port(),
            command.username(),
            command.credentialReference(),
            command.expectedHostKeyFingerprint()
        );

        hostRepository.save(host);
        return host.id();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public boolean update(UpdateCommand command) {
        Objects.requireNonNull(command, "Update host command must not be null");
        Objects.requireNonNull(command.hostId(), "Host id must not be null");

        Optional<Host> existingHost = hostRepository.findById(command.hostId());
        if (existingHost.isEmpty()) {
            return false;
        }

        Host host = existingHost.orElseThrow();
        host.updateConfiguration(
            command.displayName(),
            command.hostname(),
            command.port(),
            command.username(),
            command.credentialReference(),
            command.expectedHostKeyFingerprint()
        );

        hostRepository.save(host);
        return true;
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

        return hostRepository.findById(hostId)
            .map(this::toDetails);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Details> findAll() {
        return hostRepository.findAll().stream()
            .map(this::toDetails)
            .toList();
    }

    private Details toDetails(Host host) {
        SshConnectionTarget target = host.connectionTarget();

        return new Details(
            host.id(),
            host.displayName().value(),
            target.hostname(),
            target.port(),
            target.username(),
            target.credentialReference(),
            target.expectedHostKeyFingerprint()
        );
    }
}
