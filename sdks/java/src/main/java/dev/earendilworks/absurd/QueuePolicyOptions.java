package dev.earendilworks.absurd;

/**
 * Policy fields for {@link QueuePolicyOptions} and the persisted
 * {@link QueuePolicy}.
 */
public final class QueuePolicyOptions {
    private String partitionLookahead;
    private String partitionLookback;
    private String cleanupTtl;
    private Integer cleanupLimit;
    private QueueDetachMode detachMode;
    private String detachMinAge;
    /** Only valid for partitioned queues; {@code "enabled"} or {@code "disabled"}. */
    private String defaultPartition;

    public String partitionLookahead() { return partitionLookahead; }
    public String partitionLookback() { return partitionLookback; }
    public String cleanupTtl() { return cleanupTtl; }
    public Integer cleanupLimit() { return cleanupLimit; }
    public QueueDetachMode detachMode() { return detachMode; }
    public String detachMinAge() { return detachMinAge; }
    public String defaultPartition() { return defaultPartition; }

    public QueuePolicyOptions partitionLookahead(String v) { this.partitionLookahead = v; return this; }
    public QueuePolicyOptions partitionLookback(String v) { this.partitionLookback = v; return this; }
    public QueuePolicyOptions cleanupTtl(String v) { this.cleanupTtl = v; return this; }
    public QueuePolicyOptions cleanupLimit(int v) { this.cleanupLimit = v; return this; }
    public QueuePolicyOptions detachMode(QueueDetachMode v) { this.detachMode = v; return this; }
    public QueuePolicyOptions detachMinAge(String v) { this.detachMinAge = v; return this; }
    public QueuePolicyOptions defaultPartition(String v) { this.defaultPartition = v; return this; }

    public static QueuePolicyOptions builder() {
        return new QueuePolicyOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public QueuePolicyOptions build() { return this; }
}
