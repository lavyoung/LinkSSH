package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.SshCredentialManagement;
import com.lavyoung.ai.linkssh.execution.internal.application.SshCredentialApplicationService;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialStorePort;
import com.lavyoung.ai.linkssh.host.HostManagement;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.nio.file.Path;

/**
 * 装配本地 Windows 凭据存储。
 *
 * <p>该配置由组合根显式激活。凭据目录由 Bootstrap 完成创建、
 * 权限限制和单写入者生命周期管理，再以 Path Bean 注入。</p>
 *
 * <p>具体适配器和应用出站端口均保持在 Execution 内部，
 * 其他模块通过 Execution 的公开应用用例访问业务能力。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("local-windows")
public class WindowsCredentialConfiguration {

    /**
     * 创建当前 Windows 用户的数据加密密钥存储。
     *
     * <p>命名空间必须在应用重启后保持稳定，生产与测试使用各自的命名空间。</p>
     *
     * @param namespace 由组合根提供的非敏感应用命名空间
     * @return 保存每凭据独立 DEK 的 Windows 适配器
     * @throws IllegalArgumentException                                                                                 当命名空间格式非法时抛出
     * @throws com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException 当平台不支持或原生库加载失败时抛出
     */
    @Bean
    CredentialEncryptionKeyStore windowsCredentialEncryptionKeyStore(
        @Value("${linkssh.credentials.namespace}") String namespace) {
        return new WindowsCredentialManagerKeyStore(namespace);
    }

    /**
     * 组合凭据文件存储与平台 DEK 存储。
     *
     * <p>同一个 Bean 同时满足凭据管理端口和只读解析端口的类型要求。</p>
     *
     * @param directory 已准备完成的受限凭据目录
     * @param keyStore  Windows 数据加密密钥存储
     * @return 本地加密凭据存储
     * @throws com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException 当目录或权限不符合要求时抛出
     */
    @Bean
    SshCredentialStorePort sshCredentialStorePort(@Qualifier("linkSshCredentialDirectory") Path directory,
                                                  CredentialEncryptionKeyStore keyStore) {
        return new AesGcmCredentialFileStore(directory, keyStore);
    }

    /**
     * 装配供其他模块调用的凭据管理门面。
     *
     * @param credentialStore 已装配的受控凭据存储
     * @return 凭据管理应用用例
     * @throws NullPointerException 当存储端口为空时抛出
     */
    @Bean
    SshCredentialManagement sshCredentialManagement(SshCredentialStorePort credentialStore,
                                                    HostManagement hostManagement) {
        return new SshCredentialApplicationService(credentialStore, hostManagement);
    }
}
