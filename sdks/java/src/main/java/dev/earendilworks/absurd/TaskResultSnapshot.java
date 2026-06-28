package dev.earendilworks.absurd;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A snapshot of a task's current state, returned by
 * {@link Absurd#fetchTaskResult} and {@link Absurd#awaitTaskResult}.
 */
public final class TaskResultSnapshot {
    private final TaskResultState state;
    private final JsonNode result;
    private final JsonNode failure;

    public TaskResultSnapshot(TaskResultState state, JsonNode result, JsonNode failure) {
        this.state = state;
        this.result = result;
        this.failure = failure;
    }

    public TaskResultState state() { return state; }
    public JsonNode result() { return result; }
    public JsonNode failure() { return failure; }

    public boolean isTerminal() {
        return state != null && state.isTerminal();
    }

    @Override
    public String toString() {
        return "TaskResultSnapshot{state=" + state
                + ", result=" + (result == null ? "null" : result.toString())
                + ", failure=" + (failure == null ? "null" : failure.toString())
                + "}";
    }
}
