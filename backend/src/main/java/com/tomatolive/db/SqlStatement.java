package com.tomatolive.db;

import java.util.List;
import java.util.Objects;

public record SqlStatement(String sql, List<SqlParameter> args) {

    public SqlStatement {
        Objects.requireNonNull(sql, "sql must not be null");
        if (sql.isBlank()) {
            throw new IllegalArgumentException("sql must not be blank");
        }
        args = args == null ? List.of() : List.copyOf(args);
    }

    public static SqlStatement of(String sql, SqlParameter... args) {
        return new SqlStatement(sql, List.of(args));
    }
}
