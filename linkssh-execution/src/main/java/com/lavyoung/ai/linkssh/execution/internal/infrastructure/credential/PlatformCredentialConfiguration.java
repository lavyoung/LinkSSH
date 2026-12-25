package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreFailure;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.sun.jna.Platform;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 按真实运行平台装配本地凭据 DEK 存储。
 *
 * <p>平台分支仅负责原生密钥存储，不复制凭据文件、应用用例或 SSH 装配。
 * 当前仅实现 Windows；其他平台明确失败，不加载 Windows 原生库或弱保护替代品。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
public class PlatformCredentialConfiguration {

    /**
     * 创建当前操作系统用户的原生 DEK 存储。
     *
     * <p>命名空间由 Bootstrap 提供，生产与测试隔离，并在重启后保持稳定。
     * 尚未实现的平台不能仅凭启用本地桌面 Profile 获得凭据能力。</p>
     *
     * @param namespace 非敏感应用命名空间
     * @return 保存每凭据独立 DEK 的平台适配器
     * @throws IllegalArgumentException            当命名空间格式非法时抛出
     * @throws CredentialStoreUnavailableException 当平台未支持或原生库无法加载时抛出
     */
    @Bean
    CredentialEncryptionKeyStore credentialEncryptionKeyStore(
        @Value("${linkssh.credentials.namespace}") String namespace) {
        if (Platform.isWindows()) {
            return new WindowsCredentialManagerKeyStore(namespace);
        }
        throw new CredentialStoreUnavailableException(CredentialStoreFailure.OPERATION_UNSUPPORTED);
    }
}
