package dev.earendilworks.absurd;

/**
 * Lifecycle state of a task, as reported by {@code absurd.get_task_result}.
 */
public enum TaskResultState {
    PENDING("pending"),
    RUNNING("running"),
    SLEEPING("sleeping"),
    COMPLETED("completed"),
    FAILED("failed"),
    CANCELLED("cancelled");

    private final String sqlValue;

    TaskResultState(String sqlValue) {
        this.sqlValue = sqlValue;
    }

    public String sqlValue() {
        return sqlValue;
    }

    public static TaskResultState fromSql(String value) {
        if (value == null) {
            return null;
        }
        for (TaskResultState state : values()) {
            if (state.sqlValue.equalsIgnoreCase(value)) {
                return state;
            }
        }
        throw new AbsurdException("unknown task state: " + value);
    }

    /** True for {@link #COMPLETED}, {@link #FAILED}, {@link #CANCELLED}. */
    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
}
