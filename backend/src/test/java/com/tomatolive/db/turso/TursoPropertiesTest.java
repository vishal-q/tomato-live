package com.tomatolive.db.turso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

class TursoPropertiesTest {

    @Test
    void convertsLibSqlSchemeToHttpsPipelineEndpoint() {
        TursoProperties props = new TursoProperties();
        props.setDatabaseUrl("libsql://tomato-live-org.turso.io/");
        assertThat(props.resolvePipelineUri())
                .isEqualTo(URI.create("https://tomato-live-org.turso.io/v2/pipeline"));
    }

    @Test
    void rejectsJdbcOrUnsupportedSchemes() {
        TursoProperties props = new TursoProperties();
        props.setDatabaseUrl("jdbc:postgresql://localhost:5432/tomato_live");
        assertThatThrownBy(props::resolvePipelineUri)
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsEmbeddedCredentialsAndRedactsTokenInToString() {
        TursoProperties props = new TursoProperties();
        props.setDatabaseUrl("https://user:secret@example.turso.io");
        props.setAuthToken("super-secret-jwt-token");
        assertThatThrownBy(props::resolvePipelineUri)
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(props.toString()).doesNotContain("super-secret-jwt-token");
    }

    @Test
    void migrationSplitterIgnoresSemicolonsInStringsAndComments() {
        String sql = """
                -- comment with ; semicolon
                CREATE TABLE t (id TEXT PRIMARY KEY, note TEXT DEFAULT 'a;b');
                /* block comment ; */
                INSERT INTO t (id) VALUES ('1');
                """;
        List<String> statements = LibSqlMigrationRunner.splitStatements(sql);
        assertThat(statements).hasSize(2);
        assertThat(statements.get(0)).startsWith("CREATE TABLE t");
        assertThat(statements.get(1)).startsWith("INSERT INTO t");
    }
}
