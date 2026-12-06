package com.dam.core;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

/** SQLite 数据源：WAL 模式 + busy_timeout，读写并发安全 */
@Configuration
public class DataSourceConfig {

    @Bean
    public DataSource dataSource() {
        String url = "jdbc:sqlite:" + AppPaths.dbFile();
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setPoolName("dam-sqlite");
        cfg.setMaximumPoolSize(4);
        cfg.setConnectionInitSql("PRAGMA journal_mode=WAL");
        // xerial 驱动通过 Properties 接收 pragma
        cfg.addDataSourceProperty("busy_timeout", "8000");
        cfg.addDataSourceProperty("foreign_keys", "true");
        return new HikariDataSource(cfg);
    }
}
