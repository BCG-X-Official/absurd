package dev.earendilworks.absurd;

import java.time.Duration;

/**
 * Options for {@link TaskContext#awaitEvent} and the static
 * {@link Absurd#awaitEvent} helper.
 */
public final class AwaitEventOptions {
    private String stepName;
    private Duration timeout;

    public String stepName() { return stepName; }
    public Duration timeout() { return timeout; }

    public AwaitEventOptions stepName(String v) { this.stepName = v; return this; }
    public AwaitEventOptions timeout(Duration v) { this.timeout = v; return this; }

    public static AwaitEventOptions builder() {
        return new AwaitEventOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public AwaitEventOptions build() { return this; }
}
