package dev.earendilworks.absurd;

import java.time.Duration;

/**
 * Retry strategy for a task.  All fields are optional; {@code kind} defaults
 * to {@code "none"} in the database when omitted.
 */
public final class RetryStrategy {
    private String kind;
    private Double baseSeconds;
    private Double factor;
    private Double maxSeconds;

    public String kind() { return kind; }
    public Double baseSeconds() { return baseSeconds; }
    public Double factor() { return factor; }
    public Double maxSeconds() { return maxSeconds; }

    public RetryStrategy kind(String kind) { this.kind = kind; return this; }
    public RetryStrategy baseSeconds(double v) { this.baseSeconds = v; return this; }
    public RetryStrategy factor(double v) { this.factor = v; return this; }
    public RetryStrategy maxSeconds(double v) { this.maxSeconds = v; return this; }

    /** Convenience for an exponential strategy. */
    public static RetryStrategy exponential(double base, double factor, double max) {
        return new RetryStrategy().kind("exponential").baseSeconds(base).factor(factor).maxSeconds(max);
    }

    public static RetryStrategy fixed(double base) {
        return new RetryStrategy().kind("fixed").baseSeconds(base);
    }
}
