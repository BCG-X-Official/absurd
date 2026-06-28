package dev.earendilworks.absurd;

import dev.earendilworks.absurd.AbsurdException;

/**
 * Internal validation helpers mirroring {@code absurd.validate_queue_name}.
 */
public final class Validation {

    public static final int MAX_QUEUE_NAME_LENGTH = 57;

    private Validation() {}

    public static String validateQueueName(String queueName) {
        if (queueName == null || queueName.isEmpty()) {
            throw new AbsurdException("queue name must be provided");
        }
        if (queueName.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_QUEUE_NAME_LENGTH) {
            throw new AbsurdException("queue name \"" + queueName + "\" is too long (max " + MAX_QUEUE_NAME_LENGTH + " bytes)");
        }
        return queueName;
    }

    /** Ceiling of fractional seconds; 0 or negative durations map to 0. */
    public static int durationSeconds(java.time.Duration d) {
        if (d == null || d.isZero() || d.isNegative()) {
            return 0;
        }
        return (int) Math.ceil(d.toMillis() / 1000.0);
    }

    public static int durationSecondsOrDefault(java.time.Duration d, java.time.Duration fallback) {
        if (d == null || d.isZero() || d.isNegative()) {
            d = fallback;
        }
        return durationSeconds(d);
    }

    public static java.time.Duration positiveOr(java.time.Duration value, java.time.Duration fallback) {
        if (value == null || value.isZero() || value.isNegative()) {
            return fallback;
        }
        return value;
    }

    public static int positiveOr(int value, int fallback) {
        return value > 0 ? value : fallback;
    }

    public static String orString(String value, String fallback) {
        return (value == null || value.isEmpty()) ? fallback : value;
    }
}
