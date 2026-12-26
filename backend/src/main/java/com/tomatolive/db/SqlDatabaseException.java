package com.tomatolive.db;

public class SqlDatabaseException extends RuntimeException {

    public SqlDatabaseException(String message) {
        super(message);
    }

    public SqlDatabaseException(String message, Throwable cause) {
        super(message, cause);
    }
}
