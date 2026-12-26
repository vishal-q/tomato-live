package com.tomatolive.db.turso;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring configuration wiring the isolated {@link SqlDatabaseClient} to hosted Turso (libSQL).
 */
@Configuration
@EnableConfigurationProperties(TursoProperties.class)
public class TursoConfig {

    @Bean
    public SqlDatabaseClient sqlDatabaseClient(TursoProperties properties, ObjectMapper objectMapper) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()))
                .version(HttpClient.Version.HTTP_2)
                .build();
        return new TursoHttpDatabaseClient(
                properties.resolvePipelineUri(),
                properties.getAuthToken(),
                httpClient,
                objectMapper,
                Duration.ofMillis(properties.getRequestTimeoutMs())
        );
    }

    @Bean
    public LibSqlMigrationRunner libSqlMigrationRunner(SqlDatabaseClient sqlDatabaseClient) {
        return new LibSqlMigrationRunner(sqlDatabaseClient);
    }

    @Bean
    @ConditionalOnProperty(prefix = "turso", name = "migrations-enabled", havingValue = "true", matchIfMissing = true)
    public ApplicationRunner runLibSqlMigrationsOnStartup(LibSqlMigrationRunner migrationRunner) {
        return args -> migrationRunner.migrate();
    }
}
