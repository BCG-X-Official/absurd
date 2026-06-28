package dev.earendilworks.absurd;

import java.util.HashMap;
import java.util.Map;

/**
 * Options for {@link Absurd#spawn}.  All fields are optional.
 */
public final class SpawnOptions {
    private String queueName;
    private Integer maxAttempts;
    private RetryStrategy retryStrategy;
    private Map<String, Object> headers;
    private CancellationPolicy cancellation;
    private String idempotencyKey;

    public String queueName() { return queueName; }
    public Integer maxAttempts() { return maxAttempts; }
    public RetryStrategy retryStrategy() { return retryStrategy; }
    public Map<String, Object> headers() { return headers; }
    public CancellationPolicy cancellation() { return cancellation; }
    public String idempotencyKey() { return idempotencyKey; }

    public SpawnOptions queueName(String v) { this.queueName = v; return this; }
    public SpawnOptions maxAttempts(int v) { this.maxAttempts = v; return this; }
    public SpawnOptions retryStrategy(RetryStrategy v) { this.retryStrategy = v; return this; }
    public SpawnOptions headers(Map<String, Object> v) { this.headers = v; return this; }
    public SpawnOptions cancellation(CancellationPolicy v) { this.cancellation = v; return this; }
    public SpawnOptions idempotencyKey(String v) { this.idempotencyKey = v; return this; }

    public SpawnOptions addHeader(String key, Object value) {
        if (headers == null) {
            headers = new HashMap<>();
        }
        headers.put(key, value);
        return this;
    }

    public static SpawnOptions builder() {
        return new SpawnOptions();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public SpawnOptions build() { return this; }
}
