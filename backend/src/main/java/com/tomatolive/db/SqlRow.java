package com.tomatolive.db;

import java.util.Map;

public record SqlRow(Map<String, Object> values) {

    public SqlRow {
        values = values == null ? Map.of() : values;
    }

    public Object get(String column) {
        return values.get(column);
    }

    public boolean isNull(String column) {
        return values.get(column) == null;
    }

    public String getString(String column) {
        Object value = values.get(column);
        return value == null ? null : value.toString();
    }

    public long getLong(String column) {
        Object value = values.get(column);
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            return Long.parseLong(s);
        }
        throw new SqlDatabaseException("Column '" + column + "' is not an integer: " + value);
    }

    public int getInt(String column) {
        return Math.toIntExact(getLong(column));
    }

    public double getDouble(String column) {
        Object value = values.get(column);
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s) {
            return Double.parseDouble(s);
        }
        throw new SqlDatabaseException("Column '" + column + "' is not a float: " + value);
    }

    public boolean getBoolean(String column) {
        return getLong(column) != 0L;
    }
}
