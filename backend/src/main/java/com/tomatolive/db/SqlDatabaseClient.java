package com.tomatolive.db;

import java.util.List;
import java.util.function.Function;

/**
 * Isolated relational database port.
 *
 * Domain services and repositories depend exclusively on this interface so that
 * Turso (libSQL) can later be swapped for another SQL engine (e.g., JDBC-backed
 * relational DB) without changing business or repository contracts.
 */
public interface SqlDatabaseClient {

    /** Returns the SQL dialect identifier (e.g. "libsql"). */
    String dialectName();

    /** Executes a single parameterized SQL statement. */
    SqlResult execute(SqlStatement statement);

    /**
     * Executes multiple parameterized statements atomically inside a single transaction.
     * On failure, all statements are rolled back and a {@link SqlDatabaseException} is thrown.
     */
    List<SqlResult> executeTransaction(List<SqlStatement> statements);

    /**
     * Runs multi-step conditional logic inside an interactive IMMEDIATE transaction.
     * Callers can inspect {@code affectedRowCount()} of an earlier conditional UPDATE
     * before issuing subsequent statements or rolling back.
     */
    <T> T inTransaction(Function<SqlTransaction, T> work);

    /** Lightweight liveness check against the database. */
    boolean ping();
}
