package dev.earendilworks.absurd;

/**
 * Options for {@link Absurd#createQueue}.
 */
public final class CreateQueueOptions {
    private QueueStorageMode storageMode = QueueStorageMode.UNPARTITIONED;
    private final QueuePolicyOptions policy = QueuePolicyOptions.builder();

    public QueueStorageMode storageMode() { return storageMode; }
    public QueuePolicyOptions policy() { return policy; }

    public CreateQueueOptions storageMode(QueueStorageMode v) { this.storageMode = v; return this; }

    /** Fluent accessor that mutates the embedded policy and returns this. */
    public CreateQueueOptions policy(java.util.function.Consumer<QueuePolicyOptions> config) {
        config.accept(policy);
        return this;
    }

    public static CreateQueueOptions builder() {
        return new CreateQueueOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public CreateQueueOptions build() { return this; }
}
