package dev.earendilworks.absurd;

import java.time.Duration;
import java.util.function.Consumer;

/**
 * Options for {@link Absurd#runWorker}.
 */
public final class WorkerOptions {
    private String workerId;
    private Duration claimTimeout = Duration.ofSeconds(120);
    private int batchSize = 1;
    private int concurrency = 1;
    private Duration pollInterval = Duration.ofMillis(250);
    private Consumer<Throwable> onError;
    /** Defaults to {@code true}; set to {@code false} to keep the process alive on lease timeouts. */
    private Boolean fatalOnLeaseTimeout = Boolean.TRUE;

    public String workerId() { return workerId; }
    public Duration claimTimeout() { return claimTimeout; }
    public int batchSize() { return batchSize; }
    public int concurrency() { return concurrency; }
    public Duration pollInterval() { return pollInterval; }
    public Consumer<Throwable> onError() { return onError; }
    public Boolean fatalOnLeaseTimeout() { return fatalOnLeaseTimeout; }

    public WorkerOptions workerId(String v) { this.workerId = v; return this; }
    public WorkerOptions claimTimeout(Duration v) { this.claimTimeout = v; return this; }
    public WorkerOptions batchSize(int v) { this.batchSize = v; return this; }
    public WorkerOptions concurrency(int v) { this.concurrency = v; return this; }
    public WorkerOptions pollInterval(Duration v) { this.pollInterval = v; return this; }
    public WorkerOptions onError(Consumer<Throwable> v) { this.onError = v; return this; }
    public WorkerOptions fatalOnLeaseTimeout(boolean v) { this.fatalOnLeaseTimeout = v; return this; }

    public static WorkerOptions builder() {
        return new WorkerOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public WorkerOptions build() { return this; }
}
