package dev.earendilworks.absurd;

/**
 * Signals that a run was cancelled while it was executing.  These errors are
 * mapped from the Postgres {@code AB001} SQL state raised by the stored
 * procedures and are swallowed by the worker loop.
 */
public final class CancelledException extends AbsurdException {
    public CancelledException(String message) {
        super(message);
    }
}
