package dev.earendilworks.absurd;

/**
 * Detach mode for partitioned queue maintenance.
 */
public enum QueueDetachMode {
    NONE("none"),
    EMPTY("empty");

    private final String sqlValue;

    QueueDetachMode(String sqlValue) {
        this.sqlValue = sqlValue;
    }

    public String sqlValue() {
        return sqlValue;
    }

    public static QueueDetachMode fromSql(String value) {
        if (value == null) {
            return NONE;
        }
        for (QueueDetachMode mode : values()) {
            if (mode.sqlValue.equalsIgnoreCase(value)) {
                return mode;
            }
        }
        throw new AbsurdException("invalid queue detach mode: " + value);
    }
}
