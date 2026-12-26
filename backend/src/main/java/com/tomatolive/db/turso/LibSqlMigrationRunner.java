package com.tomatolive.db.turso;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlDatabaseException;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Lightweight SQLite/libSQL schema migration runner executed over {@link SqlDatabaseClient}.
 * Tracks applied versions and SHA-256 checksums in {@code _schema_migrations}.
 */
public class LibSqlMigrationRunner {

    private static final Logger log = LoggerFactory.getLogger(LibSqlMigrationRunner.class);
    private static final String MIGRATION_PATTERN = "classpath*:db/migration/V*.sql";

    private final SqlDatabaseClient db;
    private final PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();

    public LibSqlMigrationRunner(SqlDatabaseClient db) {
        this.db = db;
    }

    public List<String> migrate() {
        ensureHistoryTable();
        Map<String, String> applied = loadAppliedChecksums();
        List<Resource> resources = discoverMigrations();
        List<String> newlyApplied = new ArrayList<>();

        for (Resource resource : resources) {
            String filename = resource.getFilename();
            if (filename == null) {
                continue;
            }
            ParsedMigration parsed = parseFilename(filename);
            String sql = readResource(resource);
            String checksum = sha256(sql);

            if (applied.containsKey(parsed.version())) {
                String existingChecksum = applied.get(parsed.version());
                if (!existingChecksum.equals(checksum)) {
                    throw new SqlDatabaseException(
                            "Migration checksum mismatch for version " + parsed.version()
                                    + " (" + filename + "). Do not edit applied migrations.");
                }
                continue;
            }

            List<String> rawStatements = splitStatements(sql);
            boolean disableForeignKeys = rawStatements.stream()
                    .anyMatch(s -> s.replaceAll("\\s+", " ").trim()
                            .equalsIgnoreCase("PRAGMA foreign_keys = OFF"));

            List<SqlStatement> statements = rawStatements.stream()
                    .filter(s -> {
                        String norm = s.replaceAll("\\s+", " ").trim();
                        return !norm.equalsIgnoreCase("PRAGMA foreign_keys = OFF")
                                && !norm.equalsIgnoreCase("PRAGMA foreign_keys = ON");
                    })
                    .map(SqlStatement::of)
                    .collect(Collectors.toCollection(ArrayList::new));

            statements.add(SqlStatement.of(
                    "INSERT INTO _schema_migrations (version, description, checksum, applied_at) VALUES (?, ?, ?, ?)",
                    SqlParameter.text(parsed.version()),
                    SqlParameter.text(parsed.description()),
                    SqlParameter.text(checksum),
                    SqlParameter.text(Instant.now().toString())
            ));

            if (disableForeignKeys && db instanceof TursoHttpDatabaseClient turso) {
                turso.executeTransactionWithForeignKeysDisabled(statements);
            } else {
                db.executeTransaction(statements);
            }
            log.info("Applied libSQL migration {} - {}", parsed.version(), parsed.description());
            newlyApplied.add(parsed.version());
        }
        return newlyApplied;
    }

    private void ensureHistoryTable() {
        db.execute(SqlStatement.of("""
                CREATE TABLE IF NOT EXISTS _schema_migrations (
                    version TEXT PRIMARY KEY,
                    description TEXT NOT NULL,
                    checksum TEXT NOT NULL,
                    applied_at TEXT NOT NULL
                )
                """));
    }

    private Map<String, String> loadAppliedChecksums() {
        SqlResult result = db.execute(SqlStatement.of(
                "SELECT version, checksum FROM _schema_migrations ORDER BY version ASC"));
        return result.rows().stream()
                .collect(Collectors.toMap(
                        r -> r.getString("version"),
                        r -> r.getString("checksum")
                ));
    }

    private List<Resource> discoverMigrations() {
        try {
            Resource[] found = resolver.getResources(MIGRATION_PATTERN);
            return Arrays.stream(found)
                    .filter(r -> r.getFilename() != null)
                    .sorted(Comparator.comparing(r -> parseFilename(r.getFilename()).version()))
                    .toList();
        } catch (IOException ex) {
            throw new SqlDatabaseException("Failed to scan classpath migrations", ex);
        }
    }

    static List<String> splitStatements(String sql) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;

        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            char next = i + 1 < sql.length() ? sql.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (c == '\n') {
                    inLineComment = false;
                    current.append(c);
                }
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (!inSingleQuote && c == '-' && next == '-') {
                inLineComment = true;
                i++;
                continue;
            }
            if (!inSingleQuote && c == '/' && next == '*') {
                inBlockComment = true;
                i++;
                continue;
            }
            if (c == '\'') {
                current.append(c);
                if (inSingleQuote && next == '\'') {
                    current.append(next);
                    i++;
                } else {
                    inSingleQuote = !inSingleQuote;
                }
                continue;
            }
            if (!inSingleQuote && c == ';') {
                String trimmed = current.toString().trim();
                if (!trimmed.isEmpty()) {
                    statements.add(trimmed);
                }
                current.setLength(0);
                continue;
            }
            current.append(c);
        }

        String trailing = current.toString().trim();
        if (!trailing.isEmpty()) {
            statements.add(trailing);
        }
        return statements;
    }

    private ParsedMigration parseFilename(String filename) {
        if (!filename.startsWith("V") || !filename.endsWith(".sql") || !filename.contains("__")) {
            throw new SqlDatabaseException("Invalid migration filename format: " + filename);
        }
        String withoutExt = filename.substring(1, filename.length() - 4);
        int sep = withoutExt.indexOf("__");
        String version = withoutExt.substring(0, sep);
        String description = withoutExt.substring(sep + 2).replace('_', ' ');
        return new ParsedMigration(version, description);
    }

    private String readResource(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new SqlDatabaseException("Failed to read migration " + resource.getFilename(), ex);
        }
    }

    private String sha256(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new SqlDatabaseException("SHA-256 algorithm unavailable", ex);
        }
    }

    private record ParsedMigration(String version, String description) {}
}
