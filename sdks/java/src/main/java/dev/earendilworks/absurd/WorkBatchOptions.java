package dev.earendilworks.absurd;

import java.time.Duration;

/**
 * Options for a single worker batch via {@link Absurd#workBatch}.
 */
public final class WorkBatchOptions {
    private String workerId = "worker";
    private Duration claimTimeout = Duration.ofSeconds(120);
    private int batchSize = 1;

    public String workerId() { return workerId; }
    public Duration claimTimeout() { return claimTimeout; }
    public int batchSize() { return batchSize; }

    public WorkBatchOptions workerId(String v) { this.workerId = v; return this; }
    public WorkBatchOptions claimTimeout(Duration v) { this.claimTimeout = v; return this; }
    public WorkBatchOptions batchSize(int v) { this.batchSize = v; return this; }

    public static WorkBatchOptions builder() {
        return new WorkBatchOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public WorkBatchOptions build() { return this; }
}
