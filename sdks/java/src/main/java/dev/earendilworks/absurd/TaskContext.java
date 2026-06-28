package dev.earendilworks.absurd;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Carries metadata about the currently running task and exposes the durable
 * primitives: {@link #step}, {@link #beginStep}, {@link #awaitEvent},
 * {@link #sleepFor}, {@link #sleepUntil}, {@link #heartbeat},
 * {@link #awaitTaskResult} and {@link #emitEvent}.
 *
 * <p>Instances are created by the worker and passed to the registered
 * {@link TaskHandler}.  They are not safe to use from other threads than the
 * one executing the handler unless your concurrency model guarantees it; the
 * worker hands each claimed run its own context.
 */
public final class TaskContext {

    private static final Logger LOG = LoggerFactory.getLogger(TaskContext.class);
    private static final Duration MIN_HEARTBEAT_INTERVAL = Duration.ofMillis(500);

    private final Absurd client;
    private final String queueName;
    private final String taskID;
    private final String runID;
    private final String taskName;
    private final int attempt;
    private final Duration claimTimeout;

    private final Map<String, Object> headers;
    private final String wakeEvent;
    private final JsonNode eventPayload;

    private final Map<String, JsonNode> checkpointCache = new HashMap<>();
    private final Map<String, Integer> stepNameCounter = new HashMap<>();

    private final Consumer<Duration> onLeaseExtended;

    TaskContext(Absurd client, String queueName, ClaimedTask task, Duration claimTimeout,
                Consumer<Duration> onLeaseExtended) {
        this.client = client;
        this.queueName = queueName;
        this.taskID = task.taskId;
        this.runID = task.runId;
        this.taskName = task.taskName;
        this.attempt = task.attempt;
        this.claimTimeout = claimTimeout;
        this.headers = decodeHeaders(task.headers);
        this.wakeEvent = task.wakeEvent;
        this.eventPayload = task.eventPayload;
        this.onLeaseExtended = onLeaseExtended;
    }

    // ---- metadata accessors -------------------------------------------------

    public String taskID() { return taskID; }
    public String runID() { return runID; }
    public String taskName() { return taskName; }
    public String queueName() { return queueName; }
    public int attempt() { return attempt; }

    /** The wake event that resumed this run, if any. */
    public String wakeEvent() { return wakeEvent; }
    public JsonNode eventPayload() { return eventPayload; }

    /** A copy of the task's headers. */
    public Map<String, Object> headers() {
        return new LinkedHashMap<>(headers);
    }

    // ---- steps --------------------------------------------------------------

    /**
     * Runs an idempotent step whose result is checkpointed in Postgres.  On
     * replay the cached checkpoint is returned and {@code fn} is not executed.
     */
    public <T> T step(String name, Class<T> type, StepFn<T> fn) {
        return step(name, client.objectMapper().constructType(type), fn);
    }

    /** {@link #step(String, Class, StepFn)} for generic types. */
    public <T> T step(String name, TypeReference<T> type, StepFn<T> fn) {
        return step(name, client.objectMapper().getTypeFactory().constructType(type), fn);
    }

    public <T> T step(String name, JavaType type, StepFn<T> fn) {
        StepHandle<T> handle = beginStep(name, type);
        if (handle.done()) {
            return handle.state();
        }
        T value;
        try {
            value = fn.run();
        } catch (Throwable t) {
            throw rethrow(t);
        }
        return handle.complete(value);
    }

    /**
     * Begins a decomposed step, returning whether its checkpoint already
     * exists.  Use this when the checkpoint boundary is not a single inline
     * callback (for example an event-driven agent loop).
     */
    public <T> StepHandle<T> beginStep(String name, Class<T> type) {
        return beginStep(name, client.objectMapper().constructType(type));
    }

    public <T> StepHandle<T> beginStep(String name, TypeReference<T> type) {
        return beginStep(name, client.objectMapper().getTypeFactory().constructType(type));
    }

    public <T> StepHandle<T> beginStep(String name, JavaType type) {
        String checkpointName = nextCheckpointName(name);
        Optional<JsonNode> existing = lookupCheckpoint(checkpointName);
        if (existing.isEmpty()) {
            return new StepHandle<>(this, name, checkpointName, false, null, type);
        }
        T value = Json.convert(client.objectMapper(), existing.get(), type);
        return new StepHandle<>(this, name, checkpointName, true, value, type);
    }

    // ---- sleep --------------------------------------------------------------

    /** Suspends the task until {@code duration} elapses. */
    public void sleepFor(String stepName, Duration duration) {
        sleepUntil(stepName, Instant.now().plus(duration));
    }

    /** Suspends the task until the given instant. */
    public void sleepUntil(String stepName, Instant wakeAt) {
        String checkpointName = nextCheckpointName(stepName);
        Optional<JsonNode> existing = lookupCheckpoint(checkpointName);
        Instant actualWakeAt = wakeAt;
        if (existing.isPresent()) {
            String stored = existing.get().isTextual() ? existing.get().asText() : null;
            if (stored != null && !stored.isEmpty()) {
                actualWakeAt = Instant.parse(stored);
            }
        } else {
            persistCheckpoint(checkpointName, client.objectMapper().getNodeFactory().textNode(
                    wakeAt.toString()));
        }
        Duration remaining = Duration.between(Instant.now(), actualWakeAt);
        if (remaining.compareTo(Duration.ZERO) > 0) {
            scheduleRunAfter(remaining);
            throw new SuspendException("sleeping until " + actualWakeAt);
        }
    }

    // ---- events -------------------------------------------------------------

    /**
     * Durably waits for an event on this task's queue and returns its payload.
     * Throws {@link SuspendException} (caught by the worker) if the task must
     * suspend until the event arrives, or {@link AbsurdTimeoutException} if a
     * timeout is set and elapses first.
     */
    public <T> T awaitEvent(String eventName, Class<T> type, AwaitEventOptions options) {
        return awaitEvent(eventName, client.objectMapper().constructType(type), options);
    }

    public <T> T awaitEvent(String eventName, TypeReference<T> type, AwaitEventOptions options) {
        return awaitEvent(eventName, client.objectMapper().getTypeFactory().constructType(type), options);
    }

    public <T> T awaitEvent(String eventName, JavaType type, AwaitEventOptions options) {
        if (eventName == null || eventName.isBlank()) {
            throw new AbsurdException("event name must be a non-empty string");
        }
        AwaitEventOptions opts = options == null ? AwaitEventOptions.builder() : options;
        String stepName = opts.stepName() != null ? opts.stepName() : "$awaitEvent:" + eventName;
        String checkpointName = nextCheckpointName(stepName);

        Optional<JsonNode> cached = lookupCheckpoint(checkpointName);
        if (cached.isPresent()) {
            return Json.convert(client.objectMapper(), cached.get(), type);
        }

        Integer timeoutSeconds = null;
        if (opts.timeout() != null) {
            timeoutSeconds = opts.timeout().isNegative() ? 0 : Validation.durationSeconds(opts.timeout());
        }

        try (Connection c = client.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT should_suspend, payload FROM absurd.await_event(?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, queueName);
            ps.setObject(2, java.util.UUID.fromString(taskID));
            ps.setObject(3, java.util.UUID.fromString(runID));
            ps.setString(4, checkpointName);
            ps.setString(5, eventName);
            if (timeoutSeconds == null) {
                ps.setNull(6, java.sql.Types.INTEGER);
            } else {
                ps.setInt(6, timeoutSeconds);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new AbsurdException("await_event returned no row");
                }
                boolean shouldSuspend = rs.getBoolean(1);
                String payload = rs.getString(2);
                boolean wasNull = rs.wasNull();
                if (shouldSuspend) {
                    throw new SuspendException("awaiting event " + eventName);
                }
                if (wasNull) {
                    throw new AbsurdTimeoutException("timed out waiting for event \"" + eventName + "\"");
                }
                JsonNode node = Json.parse(client.objectMapper(), payload);
                checkpointCache.put(checkpointName, node);
                return Json.convert(client.objectMapper(), node, type);
            }
        } catch (AbsurdException e) {
            // Includes SuspendException; rethrow as-is.
            throw e;
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    /** Emits an event on this task's queue. */
    public void emitEvent(String eventName, Object payload) {
        client.emitEvent(queueName, eventName, payload);
    }

    // ---- awaiting other tasks -----------------------------------------------

    /**
     * Durably waits for another task (in a <em>different</em> queue) to reach a
     * terminal state and returns its snapshot.  Waiting on tasks in the same
     * queue is rejected because it can deadlock workers.
     */
    public TaskResultSnapshot awaitTaskResult(String targetQueue, String targetTaskId, AwaitTaskResultOptions options) {
        AwaitTaskResultOptions opts = options == null ? AwaitTaskResultOptions.builder() : options;
        String validated = Validation.validateQueueName(targetQueue);
        if (validated.equals(queueName)) {
            throw new AbsurdException(
                    "awaitTaskResult cannot wait on tasks in the same queue because this can deadlock workers. "
                            + "Spawn the child in a different queue.");
        }
        String stepName = opts.stepName() != null ? opts.stepName() : "$awaitTaskResult:" + targetTaskId;
        String checkpointName = nextCheckpointName(stepName);

        Optional<JsonNode> cached = lookupCheckpoint(checkpointName);
        if (cached.isPresent()) {
            return decodeSnapshot(cached.get());
        }

        Duration heartbeatInterval = claimTimeout.dividedBy(2);
        if (heartbeatInterval.compareTo(MIN_HEARTBEAT_INTERVAL) < 0) {
            heartbeatInterval = MIN_HEARTBEAT_INTERVAL;
        }

        TaskResultSnapshot snapshot = Absurd.awaitWithBackoff(
                opts.timeout(),
                () -> client.fetchTaskResult(validated, targetTaskId),
                targetTaskId,
                () -> heartbeat(claimTimeout));
        persistCheckpoint(checkpointName, toJsonNode(snapshot));
        return snapshot;
    }

    // ---- heartbeat ----------------------------------------------------------

    /** Extends the current run's lease. */
    public void heartbeat(Duration extendBy) {
        Duration lease = (extendBy == null || extendBy.isZero() || extendBy.isNegative()) ? claimTimeout : extendBy;
        int seconds = Validation.durationSeconds(lease);
        if (seconds <= 0) {
            return;
        }
        try (Connection c = client.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT absurd.extend_claim(?, ?, ?)")) {
            ps.setString(1, queueName);
            ps.setObject(2, java.util.UUID.fromString(runID));
            ps.setInt(3, seconds);
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
        if (onLeaseExtended != null) {
            onLeaseExtended.accept(lease);
        }
    }

    // ---- package-private internals ------------------------------------------

    /** Loads all committed checkpoints visible to this run into the cache. */
    void primeCheckpointCache() {
        try (Connection c = client.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT checkpoint_name, state FROM absurd.get_task_checkpoint_states(?, ?, ?)")) {
            ps.setString(1, queueName);
            ps.setObject(2, java.util.UUID.fromString(taskID));
            ps.setObject(3, java.util.UUID.fromString(runID));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    String state = rs.getString(2);
                    checkpointCache.put(name, Json.parse(client.objectMapper(), state));
                }
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    private String nextCheckpointName(String name) {
        int count = stepNameCounter.getOrDefault(name, 0) + 1;
        stepNameCounter.put(name, count);
        return count == 1 ? name : name + "#" + count;
    }

    private Optional<JsonNode> lookupCheckpoint(String checkpointName) {
        if (checkpointCache.containsKey(checkpointName)) {
            return Optional.ofNullable(checkpointCache.get(checkpointName));
        }
        try (Connection c = client.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT state FROM absurd.get_task_checkpoint_state(?, ?, ?)")) {
            ps.setString(1, queueName);
            ps.setObject(2, java.util.UUID.fromString(taskID));
            ps.setString(3, checkpointName);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String state = rs.getString(1);
                    boolean wasNull = rs.wasNull();
                    JsonNode node = wasNull ? NullNode.getInstance() : Json.parse(client.objectMapper(), state);
                    checkpointCache.put(checkpointName, node);
                    return Optional.of(node);
                }
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
        return Optional.empty();
    }

    private void persistCheckpoint(String checkpointName, JsonNode state) {
        int extendBy = Validation.durationSecondsOrDefault(claimTimeout, Absurd.DEFAULT_CLAIM_TIMEOUT);
        try (Connection c = client.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT absurd.set_task_checkpoint_state(?, ?, ?, ?::jsonb, ?, ?)")) {
            ps.setString(1, queueName);
            ps.setObject(2, java.util.UUID.fromString(taskID));
            ps.setString(3, checkpointName);
            ps.setString(4, client.objectMapper().writeValueAsString(state));
            ps.setObject(5, java.util.UUID.fromString(runID));
            if (extendBy > 0) {
                ps.setInt(6, extendBy);
            } else {
                ps.setNull(6, java.sql.Types.INTEGER);
            }
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
        checkpointCache.put(checkpointName, state);
        if (onLeaseExtended != null) {
            onLeaseExtended.accept(claimTimeout);
        }
    }

    /** Persist + return helper used by {@link StepHandle#complete}. */
    <T> T persistCheckpointAndReturn(String checkpointName, T value, JavaType type) {
        JsonNode node = client.objectMapper().valueToTree(value == null ? NullNode.getInstance() : value);
        persistCheckpoint(checkpointName, node);
        return value;
    }

    private void scheduleRunAfter(Duration delay) {
        try (Connection c = client.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT absurd.schedule_run(?, ?, absurd.current_time() + make_interval(secs => ?::double precision))")) {
            ps.setString(1, queueName);
            ps.setObject(2, java.util.UUID.fromString(runID));
            ps.setDouble(3, delay.toMillis() / 1000.0);
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    private JsonNode toJsonNode(TaskResultSnapshot snapshot) {
        com.fasterxml.jackson.databind.node.ObjectNode node =
                client.objectMapper().createObjectNode();
        node.put("state", snapshot.state() == null ? null : snapshot.state().sqlValue());
        node.set("result", snapshot.result() == null
                ? client.objectMapper().getNodeFactory().nullNode() : snapshot.result());
        node.set("failure", snapshot.failure() == null
                ? client.objectMapper().getNodeFactory().nullNode() : snapshot.failure());
        return node;
    }

    private TaskResultSnapshot decodeSnapshot(JsonNode node) {
        TaskResultState state = node.has("state") ? TaskResultState.fromSql(node.get("state").asText()) : null;
        JsonNode result = node.get("result");
        JsonNode failure = node.get("failure");
        return new TaskResultSnapshot(state, result, failure);
    }

    private Map<String, Object> decodeHeaders(JsonNode raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw == null || raw.isNull()) {
            return out;
        }
        if (!raw.isObject()) {
            throw new AbsurdException("invalid task headers: payload must be a JSON object");
        }
        raw.fields().forEachRemaining(e -> out.put(e.getKey(), client.objectMapper().convertValue(e.getValue(), Object.class)));
        return out;
    }

    /** Re-throws the throwable, unwrapping reflection invocation targets. */
    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException r) {
            throw r;
        }
        if (t instanceof Error e) {
            throw e;
        }
        throw new AbsurdException(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(), t);
    }
}
