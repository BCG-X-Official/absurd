package dev.earendilworks.absurd;

/**
 * Root type for all exceptions thrown by the Absurd SDK.
 */
public class AbsurdException extends RuntimeException {
    public AbsurdException(String message) {
        super(message);
    }

    public AbsurdException(String message, Throwable cause) {
        super(message, cause);
    }
}
