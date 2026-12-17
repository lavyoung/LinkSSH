package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.SshCredentialManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialStorePort;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Objects;
import java.util.UUID;

/**
 * 编排 SSH 凭据的受控保存和删除。
 *
 * <p>存储技术由出站端口隔离，本类不读取平台目录，
 * 不直接访问操作系统密钥链，也不操作主机配置。</p>
 *
 * <p>文件与密钥链操作不使用数据库事务包装。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Slf4j
@RequiredArgsConstructor
public final class SshCredentialApplicationService implements SshCredentialManagement {

    /**
     * 提供加密保存、删除及内部解析能力的存储端口。
     */
    @NonNull
    private final SshCredentialStorePort credentialStore;
    /**
     * 主机配置的公开应用门面。
     */
    @NonNull
    private final HostManagement hostManagement;

    @Override
    public CredentialReference savePassword(char[] password) {
        Objects.requireNonNull(password, "SSH password must not be null");
        CredentialReference reference = new CredentialReference(UUID.randomUUID());
        try (PasswordCredentialMaterial material = new PasswordCredentialMaterial(password)) {
            credentialStore.store(reference, material);
        }
        return reference;
    }

    @Override
    public HostManagement.CredentialAssociationResult configurePassword(HostId hostId, SshEndpoint expectedEndpoint, char[] password) {
        Objects.requireNonNull(hostId, "Host id must not be null");
        Objects.requireNonNull(expectedEndpoint, "Expected endpoint must not be null");
        Objects.requireNonNull(password, "SSH password must not be null");

        CredentialReference reference = savePassword(password);
        HostManagement.CredentialAssociationResult result = null;
        try {
            result = Objects.requireNonNull(hostManagement.associateCredential(new HostManagement.AssociateCredentialCommand(
                hostId,
                expectedEndpoint,
                reference
            )), "Credential association result must not be null");
        } catch (RuntimeException e) {
            log.warn("Password association outcome unknown; hostId={}, credentialReference={}", hostId.value(), reference.value());
            throw e;
        }

        if (result == HostManagement.CredentialAssociationResult.ASSOCIATED) {
            return result;
        }
        try {
            delete(reference);
        } catch (RuntimeException e) {
            log.warn("Password association rejected but cleanup failed; hostId={}, credentialReference={}, result={}", hostId.value(), reference.value(), result);
            throw new IllegalStateException("Password association rejected (" + result.name() + "), but credential cleanup failed", e);
        }
        return result;
    }

    @Override
    public boolean delete(CredentialReference reference) {
        Objects.requireNonNull(reference, "Credential reference must not be null");
        return credentialStore.delete(reference);
    }
}
