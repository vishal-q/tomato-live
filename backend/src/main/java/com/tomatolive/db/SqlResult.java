package com.tomatolive.db;

import java.util.List;
import java.util.Optional;

public record SqlResult(
        List<String> columns,
        List<SqlRow> rows,
        long affectedRowCount,
        Long lastInsertRowId
) {
    public SqlResult {
        columns = columns == null ? List.of() : List.copyOf(columns);
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    public Optional<SqlRow> firstRow() {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }
}
