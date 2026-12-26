package com.tomatolive.db.turso;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for hosted Turso (libSQL) accessed via HTTP /v2/pipeline.
 * Values are populated strictly from environment variables (TURSO_DATABASE_URL, TURSO_AUTH_TOKEN).
 */
@ConfigurationProperties(prefix = "turso")
public class TursoProperties {

    private String databaseUrl = "";
    private String authToken = "";
    private boolean migrationsEnabled = true;
    private long connectTimeoutMs = 5000;
    private long requestTimeoutMs = 5000;

    public String getDatabaseUrl() {
        return databaseUrl;
    }

    public void setDatabaseUrl(String databaseUrl) {
        this.databaseUrl = databaseUrl == null ? "" : databaseUrl.trim();
    }

    public String getAuthToken() {
        return authToken;
    }

    public void setAuthToken(String authToken) {
        this.authToken = authToken == null ? "" : authToken.trim();
    }

    public boolean isMigrationsEnabled() {
        return migrationsEnabled;
    }

    public void setMigrationsEnabled(boolean migrationsEnabled) {
        this.migrationsEnabled = migrationsEnabled;
    }

    public long getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(long connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public long getRequestTimeoutMs() {
        return requestTimeoutMs;
    }

    public void setRequestTimeoutMs(long requestTimeoutMs) {
        this.requestTimeoutMs = requestTimeoutMs;
    }

    public boolean isConfigured() {
        return !databaseUrl.isBlank();
    }

    /**
     * Converts libsql:// or https:// database URLs into the official /v2/pipeline endpoint.
     * Rejects unsupported schemes and never embeds credentials in the URI.
     */
    public URI resolvePipelineUri() {
        if (databaseUrl.isBlank()) {
            throw new IllegalStateException("TURSO_DATABASE_URL is not configured");
        }
        String normalized = databaseUrl;
        if (normalized.startsWith("libsql://")) {
            normalized = "https://" + normalized.substring("libsql://".length());
        }
        if (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        URI parsed = URI.create(normalized);
        String scheme = parsed.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException(
                    "Unsupported TURSO_DATABASE_URL scheme: expected libsql://, https://, or http://");
        }
        if (parsed.getHost() == null || parsed.getHost().isBlank()) {
            throw new IllegalArgumentException("TURSO_DATABASE_URL must include a valid host");
        }
        if (parsed.getUserInfo() != null) {
            throw new IllegalArgumentException(
                    "TURSO_DATABASE_URL must not contain embedded userinfo; pass TURSO_AUTH_TOKEN separately");
        }
        return URI.create(normalized + "/v2/pipeline");
    }

    @Override
    public String toString() {
        return "TursoProperties{databaseUrl='" + (databaseUrl.isBlank() ? "<unset>" : "<configured>")
                + "', authToken='<redacted>', migrationsEnabled=" + migrationsEnabled + "}";
    }
}
