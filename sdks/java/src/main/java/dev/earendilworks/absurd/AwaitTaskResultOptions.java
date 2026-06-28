package dev.earendilworks.absurd;

import java.time.Duration;

/**
 * Options for {@link Absurd#awaitTaskResult} and
 * {@link TaskContext#awaitTaskResult}.
 */
public final class AwaitTaskResultOptions {
    private String stepName;
    private Duration timeout;

    public String stepName() { return stepName; }
    public Duration timeout() { return timeout; }

    public AwaitTaskResultOptions stepName(String v) { this.stepName = v; return this; }
    public AwaitTaskResultOptions timeout(Duration v) { this.timeout = v; return this; }

    public static AwaitTaskResultOptions builder() {
        return new AwaitTaskResultOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public AwaitTaskResultOptions build() { return this; }
}
