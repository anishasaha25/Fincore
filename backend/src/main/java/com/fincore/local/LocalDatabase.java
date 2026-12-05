package com.fincore.local;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Local profile only: starts a real PostgreSQL 16 server from bundled binaries, with its data
 * directory kept between runs, and points the app at it. Production profiles never load this.
 */
@Configuration
@Profile("local")
public class LocalDatabase {
    private static final Logger log = LoggerFactory.getLogger(LocalDatabase.class);

    @Bean(destroyMethod = "close")
    EmbeddedPostgres embeddedPostgres(@Value("${fincore.local.pg-port}") int port,
                                      @Value("${fincore.local.data-dir}") String dataDir) throws IOException {
        Path dir = Path.of(dataDir).toAbsolutePath();
        EmbeddedPostgres pg = EmbeddedPostgres.builder()
                .setPort(port)
                .setDataDirectory(dir)
                .setCleanDataDirectory(false)
                .start();
        log.info("local PostgreSQL 16 running on port {} (data in {})", port, dir);
        return pg;
    }

    @Bean
    DataSource dataSource(EmbeddedPostgres pg) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(pg.getJdbcUrl("postgres", "postgres"));
        ds.setUsername("postgres");
        ds.setMaximumPoolSize(20);
        return ds;
    }
}
