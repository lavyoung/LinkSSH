package com.lavyoung.ai.linkssh.interfaces.internal.rest.host.request;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.util.Objects;
import java.util.UUID;

/**
 * 接收主机配置创建和完整更新的 HTTP 请求。
 *
 * <p>创建与更新共用字段校验，通过不同方法转换为对应应用命令。
 * 主机标识由更新请求的路径提供，凭据正文不进入该请求。</p>
 *
 * @param displayName                主机显示名称
 * @param hostname                   主机名或 IP 地址
 * @param port                       SSH 服务端口
 * @param username                   SSH 登录用户名
 * @param credentialReference        凭据存储中的引用标识
 * @param expectedHostKeyFingerprint 已确认的主机公钥 SHA-256 指纹
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record HostConfigurationRequest(
    @NotBlank String displayName,
    @NotBlank String hostname,
    @NotNull @Min(1) @Max(65535) Integer port,
    @NotBlank String username,
    @NotNull UUID credentialReference,
    @NotBlank
    @Pattern(regexp = "^SHA256:[A-Za-z0-9+/]{43}$")
    String expectedHostKeyFingerprint
) {

    /**
     * 将通过请求校验的数据转换为创建命令。
     *
     * @return 创建主机配置的应用命令
     * @throws NullPointerException     当必需字段缺失时抛出
     * @throws IllegalArgumentException 当指纹格式非法时抛出
     */
    public HostManagement.CreateCommand toCreateCommand() {
        return new HostManagement.CreateCommand(
            displayName,
            hostname,
            port,
            username,
            new CredentialReference(credentialReference),
            new SshHostKeyFingerprint(expectedHostKeyFingerprint)
        );
    }

    /**
     * 将路径标识和通过请求校验的数据转换为更新命令。
     *
     * @param hostId 请求路径指定的主机标识
     * @return 完整更新主机配置的应用命令
     * @throws NullPointerException     当主机标识或必需字段缺失时抛出
     * @throws IllegalArgumentException 当指纹格式非法时抛出
     */
    public HostManagement.UpdateCommand toUpdateCommand(HostId hostId) {
        Objects.requireNonNull(hostId, "Host id must not be null");

        return new HostManagement.UpdateCommand(
            hostId,
            displayName,
            hostname,
            port,
            username,
            new CredentialReference(credentialReference),
            new SshHostKeyFingerprint(expectedHostKeyFingerprint)
        );
    }
}
