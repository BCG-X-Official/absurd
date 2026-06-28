package dev.earendilworks.absurd;

/**
 * Thrown when a durable wait ({@link Absurd#awaitTaskResult} or
 * {@link TaskContext#awaitEvent}) times out before reaching a terminal state.
 */
public final class AbsurdTimeoutException extends AbsurdException {
    public AbsurdTimeoutException(String message) {
        super(message);
    }
}
