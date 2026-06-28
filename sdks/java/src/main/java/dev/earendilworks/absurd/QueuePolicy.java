package dev.earendilworks.absurd;

/**
 * Persisted maintenance policy metadata for a queue, as returned by
 * {@link Absurd#getQueuePolicy}.
 */
public record QueuePolicy(
        String queueName,
        QueueStorageMode storageMode,
        String defaultPartition,
        String partitionLookahead,
        String partitionLookback,
        String cleanupTtl,
        Integer cleanupLimit,
        QueueDetachMode detachMode,
        String detachMinAge
) {}
