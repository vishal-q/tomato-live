package com.tomatolive.db;

/**
 * Strictly typed SQL parameter to enforce parameterized queries and prevent SQL injection.
 */
public sealed interface SqlParameter {

    record Null() implements SqlParameter {}

    record Text(String value) implements SqlParameter {}

    record Int(long value) implements SqlParameter {}

    record Real(double value) implements SqlParameter {}

    record Blob(byte[] value) implements SqlParameter {}

    static SqlParameter text(String value) {
        return value == null ? new Null() : new Text(value);
    }

    static SqlParameter integer(Long value) {
        return value == null ? new Null() : new Int(value);
    }

    static SqlParameter integer(long value) {
        return new Int(value);
    }

    static SqlParameter real(Double value) {
        return value == null ? new Null() : new Real(value);
    }

    static SqlParameter bool(boolean value) {
        return new Int(value ? 1L : 0L);
    }

    static SqlParameter blob(byte[] value) {
        return value == null ? new Null() : new Blob(value);
    }
}
