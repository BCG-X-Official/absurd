package dev.earendilworks.absurd;

/**
 * Raised internally to signal that a task wants to suspend (sleep or wait for
 * an event).  Worker code catches this and stops executing the current run
 * without recording a failure.  Application code normally never sees it: the
 * {@link TaskContext#sleepFor}, {@link TaskContext#sleepUntil} and
 * {@link TaskContext#awaitEvent} helpers throw it for them.
 */
public final class SuspendException extends AbsurdException {
    public SuspendException(String message) {
        super(message);
    }
}
