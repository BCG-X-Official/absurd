package dev.earendilworks.absurd;

/**
 * Options for {@link Absurd#retryTask}.
 */
public final class RetryTaskOptions {
    private Integer maxAttempts;
    private boolean spawnNew;

    public Integer maxAttempts() { return maxAttempts; }
    public boolean spawnNew() { return spawnNew; }

    public RetryTaskOptions maxAttempts(int v) { this.maxAttempts = v; return this; }
    public RetryTaskOptions spawnNew(boolean v) { this.spawnNew = v; return this; }

    public static RetryTaskOptions builder() {
        return new RetryTaskOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public RetryTaskOptions build() { return this; }
}
