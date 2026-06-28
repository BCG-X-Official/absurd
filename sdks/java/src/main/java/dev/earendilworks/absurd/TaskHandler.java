package dev.earendilworks.absurd;

/**
 * Functional interface for a registered task handler.
 *
 * <p>The handler receives the {@link TaskContext} for the running task (use it
 * for {@code step}, {@code awaitEvent}, {@code sleepFor}, {@code heartbeat},
 * etc.) and the deserialized parameter value.  Any thrown {@link Throwable}
 * (other than the internal {@link SuspendException}) fails the current run and
 * schedules a retry according to the task's retry strategy.
 *
 * @param <P> the parameter type, deserialized from the spawn JSON payload
 * @param <R> the result type, serialized to JSON on success
 */
@FunctionalInterface
public interface TaskHandler<P, R> {
    R handle(TaskContext ctx, P params) throws Throwable;
}
