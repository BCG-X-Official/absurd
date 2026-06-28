package dev.earendilworks.absurd;

/**
 * Options for a registered task.  All fields are optional and fall back to the
 * client defaults.
 */
public final class TaskOptions {
    private String queueName;
    private Integer defaultMaxAttempts;
    private CancellationPolicy defaultCancellation;

    public String queueName() { return queueName; }
    public Integer defaultMaxAttempts() { return defaultMaxAttempts; }
    public CancellationPolicy defaultCancellation() { return defaultCancellation; }

    public TaskOptions queueName(String v) { this.queueName = v; return this; }
    public TaskOptions defaultMaxAttempts(int v) { this.defaultMaxAttempts = v; return this; }
    public TaskOptions defaultCancellation(CancellationPolicy v) { this.defaultCancellation = v; return this; }

    public static TaskOptions builder() {
        return new TaskOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public TaskOptions build() { return this; }
}
