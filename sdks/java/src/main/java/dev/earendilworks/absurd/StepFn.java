package dev.earendilworks.absurd;

/**
 * A functional callback executed inside {@link TaskContext#step(String,
 * Class, StepFn)}.  It may return a value or throw; any thrown {@link Throwable}
 * (other than the internal {@link SuspendException}) aborts the step without
 * recording a checkpoint.
 *
 * <p>The callback takes no arguments: capture the enclosing {@link TaskContext}
 * from the task handler's scope if you need to nest steps, sleep, or await
 * events inside it.
 *
 * @param <T> the result type, serialized to JSON and stored as the checkpoint
 */
@FunctionalInterface
public interface StepFn<T> {
    T run() throws Throwable;
}
