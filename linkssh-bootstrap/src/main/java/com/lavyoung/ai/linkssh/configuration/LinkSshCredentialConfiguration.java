package com.lavyoung.ai.linkssh.configuration;

import com.lavyoung.ai.linkssh.directory.LinkSshCredentialDirectory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 为本地 Windows 凭据存储提供目录和生命周期资源。
 *
 * <p>本配置只提供中立的 Path Bean。Execution 的内部配置负责消费目录，
 * 并组合平台密钥存储与加密文件存储。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("local-windows")
public class LinkSshCredentialConfiguration {

    /**
     * 准备凭据目录并持有应用生命周期内的独占锁。
     *
     * @param configuredDirectory 配置的应用专用凭据目录
     * @return 已取得独占锁的目录生命周期对象
     * @throws IOException           当目录或文件锁无法访问时抛出
     * @throws IllegalStateException 当目录已被其他实例使用时抛出
     */
    @Bean(destroyMethod = "close")
    LinkSshCredentialDirectory linkSshCredentialDirectoryLifecycle(
        @Value("${linkssh.credentials.directory}") String configuredDirectory) throws IOException {
        return LinkSshCredentialDirectory.open(Path.of(configuredDirectory));
    }

    /**
     * 暴露供 Execution 内部配置消费的凭据目录。
     *
     * @param lifecycle 已持有独占锁的目录生命周期对象
     * @return 受生命周期锁保护的凭据目录
     */
    @Bean
    Path linkSshCredentialDirectory(LinkSshCredentialDirectory lifecycle) {
        return lifecycle.directory();
    }
}
