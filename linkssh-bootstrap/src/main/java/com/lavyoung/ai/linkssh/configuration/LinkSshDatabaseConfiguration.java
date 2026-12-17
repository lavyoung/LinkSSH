package com.lavyoung.ai.linkssh.configuration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 装配 LinkSSH 运行时使用的 SQLite 数据源。
 *
 * <p>该配置只负责部署层面的数据库位置和连接参数，不包含 Host、Execution
 * 或其他限界上下文的业务规则。数据库文件始终位于外部可变数据目录中，
 * 不写入应用安装目录。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@Configuration(proxyBeanMethods = false)
public class LinkSshDatabaseConfiguration {

    private static final String DATABASE_FILE_NAME = "linkssh.db";
    private static final int BUSY_TIMEOUT_MILLISECONDS = 5_000;

    /**
     * 创建应用共享的 SQLite 数据源。
     *
     * @param configuredDataDirectory 配置的可变数据目录
     * @return SQLite 数据源
     * @throws IllegalStateException 当数据目录无法创建时抛出
     */
    @Bean
    DataSource linkSshDataSources(@Value("${linkssh.storage.directory}") String configuredDataDirectory) {
        Path dataDirectory = Path.of(configuredDataDirectory).toAbsolutePath().normalize();
        try {
            Files.createDirectories(dataDirectory);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create LinkSSH data directory", e);
        }
        SQLiteConfig sqLiteConfig = new SQLiteConfig();
        sqLiteConfig.enforceForeignKeys(true);
        sqLiteConfig.setBusyTimeout(BUSY_TIMEOUT_MILLISECONDS);
        sqLiteConfig.setJournalMode(SQLiteConfig.JournalMode.WAL);

        SQLiteDataSource dataSource = new SQLiteDataSource(sqLiteConfig);
        dataSource.setUrl("jdbc:sqlite:" + dataDirectory.resolve(DATABASE_FILE_NAME).toString().replace('\\', '/'));
        return dataSource;
    }
}
