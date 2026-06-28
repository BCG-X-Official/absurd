package dev.earendilworks.absurd;

/**
 * Thrown when a {@code Step} / {@code awaitEvent} / {@code awaitTaskResult}
 * helper is called outside of a running task.
 */
public final class NoTaskContextException extends AbsurdException {
    public NoTaskContextException() {
        super("absurd: no task context available; this call must be made from inside a registered task handler");
    }
}
