package dev.earendilworks.absurd;

/**
 * Signals that a run has already failed and cannot be completed or checkpointed.
 * Mapped from the Postgres {@code AB002} SQL state.
 */
public final class FailedRunException extends AbsurdException {
    public FailedRunException(String message) {
        super(message);
    }
}
