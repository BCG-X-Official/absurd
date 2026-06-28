package dev.earendilworks.absurd;

/**
 * Result of {@link Absurd#spawn} / {@link Absurd#retryTask}.
 */
public record SpawnResult(String taskId, String runId, int attempt, boolean created) {

    /**
     * @return {@code true} when this is an idempotent spawn that matched an
     *         existing task.  In that case {@code runId} and {@code attempt}
     *         may be null/zero (the database returns null run/attempt).
     */
    public boolean alreadyExisted() {
        return !created;
    }
}
