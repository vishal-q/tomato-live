package com.tomatolive.db.turso;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlDatabaseException;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.db.SqlTransaction;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Turso (libSQL) implementation of {@link SqlDatabaseClient} using Turso's official
 * Hrana-over-HTTP {@code POST /v2/pipeline} API.
 *
 * <p>Design notes:
 * <ul>
 *   <li>Uses Java 21's standard {@link HttpClient} + Jackson — zero unverified JDBC drivers.</li>
 *   <li>All parameters are sent as typed Hrana {@code args} (never concatenated into SQL).</li>
 *   <li>{@link #executeTransaction(List)} uses a single HTTP round-trip batch with conditional
 *       {@code ok} steps wrapping {@code BEGIN IMMEDIATE} ... {@code COMMIT} / {@code ROLLBACK}.</li>
 *   <li>{@link #inTransaction(Function)} uses Turso's {@code baton} token with explicit
 *       {@code ROLLBACK} and {@code close} cleanup so callers can branch on {@code affectedRowCount()}.</li>
 *   <li>Never logs or exposes {@code TURSO_AUTH_TOKEN} in exceptions or error messages.</li>
 * </ul>
 */
public class TursoHttpDatabaseClient implements SqlDatabaseClient {

    private static final String DIALECT = "libsql";

    private final URI pipelineUri;
    private final String authToken;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Duration requestTimeout;

    public TursoHttpDatabaseClient(
            URI pipelineUri,
            String authToken,
            HttpClient httpClient,
            ObjectMapper objectMapper,
            Duration requestTimeout
    ) {
        this.pipelineUri = Objects.requireNonNull(pipelineUri, "pipelineUri must not be null");
        this.authToken = authToken == null ? "" : authToken.trim();
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.requestTimeout = requestTimeout == null ? Duration.ofSeconds(5) : requestTimeout;
        if ("https".equalsIgnoreCase(pipelineUri.getScheme()) && this.authToken.isBlank()) {
            throw new IllegalStateException(
                    "TURSO_AUTH_TOKEN is required when connecting to hosted Turso over HTTPS");
        }
    }

    @Override
    public String dialectName() {
        return DIALECT;
    }

    @Override
    public SqlResult execute(SqlStatement statement) {
        Objects.requireNonNull(statement, "statement must not be null");
        ObjectNode payload = objectMapper.createObjectNode();
        ArrayNode requests = payload.putArray("requests");
        requests.add(buildExecuteRequest(statement));
        requests.addObject().put("type", "close");

        JsonNode response = sendPipeline(payload);
        JsonNode results = response.path("results");
        if (!results.isArray() || results.isEmpty()) {
            throw new SqlDatabaseException("Turso pipeline returned empty results");
        }
        return parseExecuteEntry(results.get(0));
    }

    @Override
    public List<SqlResult> executeTransaction(List<SqlStatement> statements) {
        if (statements == null || statements.isEmpty()) {
            return List.of();
        }
        ObjectNode payload = objectMapper.createObjectNode();
        ArrayNode requests = payload.putArray("requests");
        ObjectNode batchReq = requests.addObject();
        batchReq.put("type", "batch");
        ArrayNode steps = batchReq.putObject("batch").putArray("steps");

        // Step 0: BEGIN IMMEDIATE to acquire write lock immediately and avoid mid-tx SQLITE_BUSY
        ObjectNode beginStep = steps.addObject();
        beginStep.set("stmt", buildStmtObject(SqlStatement.of("BEGIN IMMEDIATE")));

        int prevOkStep = 0;
        for (SqlStatement statement : statements) {
            ObjectNode step = steps.addObject();
            step.putObject("condition")
                    .put("type", "ok")
                    .put("step", prevOkStep);
            step.set("stmt", buildStmtObject(statement));
            prevOkStep++;
        }

        int commitStepIndex = prevOkStep + 1;
        ObjectNode commitStep = steps.addObject();
        commitStep.putObject("condition")
                .put("type", "ok")
                .put("step", prevOkStep);
        commitStep.set("stmt", buildStmtObject(SqlStatement.of("COMMIT")));

        // Roll back if the final data step failed
        ObjectNode rollbackStep = steps.addObject();
        ObjectNode notCond = rollbackStep.putObject("condition");
        notCond.put("type", "not");
        notCond.putObject("cond")
                .put("type", "ok")
                .put("step", prevOkStep);
        rollbackStep.set("stmt", buildStmtObject(SqlStatement.of("ROLLBACK")));

        requests.addObject().put("type", "close");

        JsonNode response = sendPipeline(payload);
        JsonNode batchEntry = response.path("results").path(0);
        if (!"ok".equals(batchEntry.path("type").asText())) {
            throw new SqlDatabaseException(extractErrorMessage(batchEntry));
        }

        JsonNode stepErrors = batchEntry.path("response").path("result").path("step_errors");
        if (stepErrors.isArray()) {
            for (JsonNode err : stepErrors) {
                if (err != null && !err.isNull()) {
                    throw new SqlDatabaseException("Transaction rolled back: "
                            + err.path("message").asText("statement failed"));
                }
            }
        }

        JsonNode stepResults = batchEntry.path("response").path("result").path("step_results");
        if (!stepResults.isArray() || stepResults.size() <= commitStepIndex) {
            throw new SqlDatabaseException("Turso batch response missing expected step results");
        }

        List<SqlResult> outputs = new ArrayList<>(statements.size());
        for (int i = 1; i <= statements.size(); i++) {
            JsonNode stepRes = stepResults.get(i);
            outputs.add(parseStmtResult(stepRes));
        }
        return outputs;
    }

    /**
     * Executes table-rebuild migrations safely on Turso/libSQL by toggling
     * {@code PRAGMA foreign_keys} outside {@code BEGIN IMMEDIATE} / {@code COMMIT}
     * on the exact same Hrana stream.
     */
    List<SqlResult> executeTransactionWithForeignKeysDisabled(List<SqlStatement> statements) {
        if (statements == null || statements.isEmpty()) {
            return List.of();
        }
        ObjectNode payload = objectMapper.createObjectNode();
        ArrayNode requests = payload.putArray("requests");
        ObjectNode batchReq = requests.addObject();
        batchReq.put("type", "batch");
        ArrayNode steps = batchReq.putObject("batch").putArray("steps");

        // Step 0: disable foreign keys outside the transaction
        steps.addObject().set("stmt", buildStmtObject(SqlStatement.of("PRAGMA foreign_keys = OFF")));

        // Step 1: BEGIN IMMEDIATE
        ObjectNode beginStep = steps.addObject();
        beginStep.putObject("condition").put("type", "ok").put("step", 0);
        beginStep.set("stmt", buildStmtObject(SqlStatement.of("BEGIN IMMEDIATE")));

        int prevOkStep = 1;
        for (SqlStatement statement : statements) {
            ObjectNode step = steps.addObject();
            step.putObject("condition").put("type", "ok").put("step", prevOkStep);
            step.set("stmt", buildStmtObject(statement));
            prevOkStep++;
        }

        int commitStepIndex = prevOkStep + 1;
        ObjectNode commitStep = steps.addObject();
        commitStep.putObject("condition").put("type", "ok").put("step", prevOkStep);
        commitStep.set("stmt", buildStmtObject(SqlStatement.of("COMMIT")));

        ObjectNode rollbackStep = steps.addObject();
        rollbackStep.putObject("condition")
                .put("type", "not")
                .putObject("cond")
                .put("type", "ok")
                .put("step", prevOkStep);
        rollbackStep.set("stmt", buildStmtObject(SqlStatement.of("ROLLBACK")));

        // Always re-enable foreign keys before closing the stream
        steps.addObject().set("stmt", buildStmtObject(SqlStatement.of("PRAGMA foreign_keys = ON")));

        requests.addObject().put("type", "close");

        JsonNode response = sendPipeline(payload);
        JsonNode batchEntry = response.path("results").path(0);
        if (!"ok".equals(batchEntry.path("type").asText())) {
            throw new SqlDatabaseException(extractErrorMessage(batchEntry));
        }

        JsonNode stepErrors = batchEntry.path("response").path("result").path("step_errors");
        if (stepErrors.isArray()) {
            for (JsonNode err : stepErrors) {
                if (err != null && !err.isNull()) {
                    throw new SqlDatabaseException("Migration transaction rolled back: "
                            + err.path("message").asText("statement failed"));
                }
            }
        }

        JsonNode stepResults = batchEntry.path("response").path("result").path("step_results");
        if (!stepResults.isArray() || stepResults.size() <= commitStepIndex) {
            throw new SqlDatabaseException("Turso migration batch response missing expected step results");
        }

        List<SqlResult> outputs = new ArrayList<>(statements.size());
        for (int i = 2; i < 2 + statements.size(); i++) {
            outputs.add(parseStmtResult(stepResults.get(i)));
        }
        return outputs;
    }

    @Override
    public <T> T inTransaction(Function<SqlTransaction, T> work) {
        Objects.requireNonNull(work, "work must not be null");
        BatonSession session = new BatonSession();
        session.executeInternal(SqlStatement.of("BEGIN IMMEDIATE"), false);
        try {
            T result = work.apply(session);
            if (!session.rolledBack) {
                session.executeInternal(SqlStatement.of("COMMIT"), true);
            }
            return result;
        } catch (RuntimeException ex) {
            session.rollbackQuietly();
            throw ex;
        } finally {
            session.closeQuietly();
        }
    }

    @Override
    public boolean ping() {
        try {
            SqlResult result = execute(SqlStatement.of("SELECT 1 AS ok"));
            return result.firstRow().map(r -> r.getLong("ok") == 1L).orElse(false);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private ObjectNode buildExecuteRequest(SqlStatement statement) {
        ObjectNode req = objectMapper.createObjectNode();
        req.put("type", "execute");
        req.set("stmt", buildStmtObject(statement));
        return req;
    }

    private ObjectNode buildStmtObject(SqlStatement statement) {
        ObjectNode stmt = objectMapper.createObjectNode();
        stmt.put("sql", statement.sql());
        if (!statement.args().isEmpty()) {
            ArrayNode args = stmt.putArray("args");
            for (SqlParameter param : statement.args()) {
                args.add(serializeParameter(param));
            }
        }
        return stmt;
    }

    private ObjectNode serializeParameter(SqlParameter param) {
        ObjectNode node = objectMapper.createObjectNode();
        switch (param) {
            case SqlParameter.Null ignored -> node.put("type", "null");
            case SqlParameter.Text t -> {
                node.put("type", "text");
                node.put("value", t.value());
            }
            case SqlParameter.Int i -> {
                // Hrana v2 encodes integers as decimal strings to avoid JS precision loss
                node.put("type", "integer");
                node.put("value", Long.toString(i.value()));
            }
            case SqlParameter.Real r -> {
                node.put("type", "float");
                node.put("value", r.value());
            }
            case SqlParameter.Blob b -> {
                node.put("type", "blob");
                node.put("base64", Base64.getEncoder().encodeToString(b.value()));
            }
        }
        return node;
    }

    private JsonNode sendPipeline(ObjectNode payload) {
        try {
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest.Builder builder = HttpRequest.newBuilder(pipelineUri)
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (!authToken.isBlank()) {
                builder.header("Authorization", "Bearer " + authToken);
            }

            HttpResponse<String> response = httpClient.send(
                    builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw new SqlDatabaseException("Turso pipeline HTTP error: status " + status);
            }
            return objectMapper.readTree(response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SqlDatabaseException("Interrupted while calling Turso pipeline", ex);
        } catch (IOException ex) {
            throw new SqlDatabaseException("Network or JSON error calling Turso pipeline", ex);
        }
    }

    private SqlResult parseExecuteEntry(JsonNode entry) {
        if (!"ok".equals(entry.path("type").asText())) {
            throw new SqlDatabaseException(extractErrorMessage(entry));
        }
        return parseStmtResult(entry.path("response").path("result"));
    }

    private SqlResult parseStmtResult(JsonNode result) {
        if (result == null || result.isMissingNode() || result.isNull()) {
            return new SqlResult(List.of(), List.of(), 0L, null);
        }

        List<String> columns = new ArrayList<>();
        JsonNode colsNode = result.path("cols");
        if (colsNode.isArray()) {
            for (JsonNode col : colsNode) {
                columns.add(col.path("name").asText(""));
            }
        }

        List<SqlRow> rows = new ArrayList<>();
        JsonNode rowsNode = result.path("rows");
        if (rowsNode.isArray()) {
            for (JsonNode rowNode : rowsNode) {
                Map<String, Object> map = new LinkedHashMap<>();
                for (int i = 0; i < columns.size(); i++) {
                    map.put(columns.get(i), decodeValue(rowNode.path(i)));
                }
                rows.add(new SqlRow(map));
            }
        }

        long affectedRowCount = result.path("affected_row_count").asLong(0L);
        JsonNode lastInsertNode = result.path("last_insert_rowid");
        Long lastInsertRowId = (lastInsertNode == null || lastInsertNode.isMissingNode() || lastInsertNode.isNull())
                ? null
                : Long.parseLong(lastInsertNode.asText());

        return new SqlResult(columns, rows, affectedRowCount, lastInsertRowId);
    }

    private Object decodeValue(JsonNode cell) {
        if (cell == null || cell.isMissingNode() || cell.isNull()) {
            return null;
        }
        String type = cell.path("type").asText("null");
        return switch (type) {
            case "null" -> null;
            case "integer" -> Long.parseLong(cell.path("value").asText("0"));
            case "float" -> cell.path("value").asDouble();
            case "text" -> cell.path("value").asText();
            case "blob" -> Base64.getDecoder().decode(cell.path("base64").asText(""));
            default -> cell.path("value").asText(null);
        };
    }

    private String extractErrorMessage(JsonNode entry) {
        String message = entry.path("error").path("message").asText();
        return message == null || message.isBlank() ? "Turso SQL execution failed" : message;
    }

    private final class BatonSession implements SqlTransaction {
        private String baton;
        private boolean closed;
        private boolean rolledBack;

        @Override
        public SqlResult execute(SqlStatement statement) {
            if (closed || rolledBack) {
                throw new SqlDatabaseException("Transaction is no longer active");
            }
            return executeInternal(statement, false);
        }

        @Override
        public void rollback() {
            if (closed || rolledBack) {
                return;
            }
            rolledBack = true;
            executeInternal(SqlStatement.of("ROLLBACK"), true);
        }

        SqlResult executeInternal(SqlStatement statement, boolean closeAfter) {
            ObjectNode payload = objectMapper.createObjectNode();
            if (baton != null) {
                payload.put("baton", baton);
            }
            ArrayNode requests = payload.putArray("requests");
            requests.add(buildExecuteRequest(statement));
            if (closeAfter) {
                requests.addObject().put("type", "close");
            }

            JsonNode response = sendPipeline(payload);
            JsonNode nextBaton = response.path("baton");
            this.baton = (nextBaton == null || nextBaton.isMissingNode() || nextBaton.isNull())
                    ? null
                    : nextBaton.asText();
            if (closeAfter) {
                this.closed = true;
            }
            return parseExecuteEntry(response.path("results").path(0));
        }

        void rollbackQuietly() {
            if (closed || rolledBack || baton == null) {
                return;
            }
            try {
                rolledBack = true;
                executeInternal(SqlStatement.of("ROLLBACK"), true);
            } catch (RuntimeException ignored) {
                // Ensure close attempt still happens in finally
            }
        }

        void closeQuietly() {
            if (closed || baton == null) {
                return;
            }
            try {
                ObjectNode payload = objectMapper.createObjectNode();
                payload.put("baton", baton);
                payload.putArray("requests").addObject().put("type", "close");
                sendPipeline(payload);
            } catch (RuntimeException ignored) {
                // Turso automatically reaps idle batons after 10 seconds
            } finally {
                closed = true;
                baton = null;
            }
        }
    }
}
