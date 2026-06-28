package dev.earendilworks.absurd;

/**
 * Cancellation policy for a task, expressed in seconds.  Both fields are
 * optional; a null/zero value disables that particular rule.
 */
public final class CancellationPolicy {
    private Long maxDurationSeconds;
    private Long maxDelaySeconds;

    public Long maxDurationSeconds() { return maxDurationSeconds; }
    public Long maxDelaySeconds() { return maxDelaySeconds; }

    public CancellationPolicy maxDurationSeconds(long v) { this.maxDurationSeconds = v; return this; }
    public CancellationPolicy maxDelaySeconds(long v) { this.maxDelaySeconds = v; return this; }

    public CancellationPolicy maxDuration(java.time.Duration d) {
        this.maxDurationSeconds = d.getSeconds();
        return this;
    }

    public CancellationPolicy maxDelay(java.time.Duration d) {
        this.maxDelaySeconds = d.getSeconds();
        return this;
    }

    /** Null-preserving copy, used internally when cloning a task's default policy. */
    public CancellationPolicy copy() {
        CancellationPolicy c = new CancellationPolicy();
        c.maxDurationSeconds = this.maxDurationSeconds;
        c.maxDelaySeconds = this.maxDelaySeconds;
        return c;
    }
}
