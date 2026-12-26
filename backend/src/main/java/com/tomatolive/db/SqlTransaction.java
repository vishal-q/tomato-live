package com.tomatolive.db;

/**
 * Handle to an active atomic database transaction.
 * Implementations guarantee rollback if the caller invokes {@link #rollback()}
 * or throws an exception out of {@link SqlDatabaseClient#inTransaction}.
 */
public interface SqlTransaction {

    SqlResult execute(SqlStatement statement);

    void rollback();
}
