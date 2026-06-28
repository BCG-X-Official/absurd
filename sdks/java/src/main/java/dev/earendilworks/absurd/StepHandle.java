package dev.earendilworks.absurd;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Result of {@link TaskContext#beginStep}.  When {@link #done()} is {@code true}
 * the step already has a committed checkpoint and its state is available via
 * {@link #state()}; otherwise call {@link #complete(Object)} to persist it.
 *
 * <p>{@link StepHandle} is intentionally generic on the deserialized state type.
 */
public final class StepHandle<T> {
    private final TaskContext ctx;
    private final String name;
    private final String checkpointName;
    private final boolean done;
    private final T state;
    private final JavaType type;

    StepHandle(TaskContext ctx, String name, String checkpointName, boolean done, T state, JavaType type) {
        this.ctx = ctx;
        this.name = name;
        this.checkpointName = checkpointName;
        this.done = done;
        this.state = state;
        this.type = type;
    }

    public String name() { return name; }
    public boolean done() { return done; }
    public T state() { return state; }

    /** Persists the step result and returns it.  No-op when already done. */
    public T complete(T value) {
        if (done) {
            return state;
        }
        return ctx.persistCheckpointAndReturn(checkpointName, value, type);
    }
}
