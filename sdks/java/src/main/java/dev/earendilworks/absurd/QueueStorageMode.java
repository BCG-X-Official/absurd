package dev.earendilworks.absurd;

/**
 * Storage mode for a queue.
 */
public enum QueueStorageMode {
    UNPARTITIONED("unpartitioned"),
    PARTITIONED("partitioned");

    private final String sqlValue;

    QueueStorageMode(String sqlValue) {
        this.sqlValue = sqlValue;
    }

    public String sqlValue() {
        return sqlValue;
    }

    public static QueueStorageMode fromSql(String value) {
        if (value == null) {
            return UNPARTITIONED;
        }
        for (QueueStorageMode mode : values()) {
            if (mode.sqlValue.equalsIgnoreCase(value)) {
                return mode;
            }
        }
        throw new AbsurdException("invalid queue storage mode: " + value);
    }
}
