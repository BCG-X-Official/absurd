package dev.earendilworks.absurd;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import org.postgresql.ds.PGSimpleDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The Absurd SDK client.  Construct one with {@link #builder()} and
 * {@link Options}, register {@link TaskDefinition}s, then either
 * {@link #spawn} tasks or {@link #runWorker} to process them.
 *
 * <pre>{@code
 * Absurd app = Absurd.builder()
 *     .queueName("default")
 *     .databaseUrl("jdbc:postgresql://localhost/absurd")
 *     .build();
 *
 * app.register(Absurd.task("provision-user",
 *     new TypeReference<ProvisionUserParams>(){},
 *     (ctx, params) -> { ... }));
 *
 * app.runWorker(WorkerOptions.builder().concurrency(4).build());
 * }</pre>
 */
public final class Absurd implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Absurd.class);

    static final String DEFAULT_QUEUE_NAME = "default";
    static final int DEFAULT_MAX_ATTEMPTS = 5;
    static final java.time.Duration DEFAULT_CLAIM_TIMEOUT = java.time.Duration.ofSeconds(120);
    static final java.time.Duration INITIAL_BACKOFF = java.time.Duration.ofMillis(50);
    static final java.time.Duration MAX_BACKOFF = java.time.Duration.ofSeconds(1);

    private final DataSource dataSource;
    private final boolean ownsDataSource;
    private final ObjectMapper objectMapper;
    private final String queueName;
    private final int defaultMaxAttempts;
    private final Hooks hooks;

    private final Map<String, RegisteredTask> registry = new ConcurrentHashMap<>();
    private final Worker worker;

    private Absurd(DataSource dataSource, boolean ownsDataSource, ObjectMapper objectMapper,
                   String queueName, int defaultMaxAttempts, Hooks hooks) {
        this.dataSource = dataSource;
        this.ownsDataSource = ownsDataSource;
        this.objectMapper = objectMapper;
        this.queueName = queueName;
        this.defaultMaxAttempts = defaultMaxAttempts;
        this.hooks = hooks == null ? Hooks.builder() : hooks;
        this.worker = new Worker(this);
    }

    // ---- construction -------------------------------------------------------

    public static Options builder() {
        return new Options();
    }

    /** Builds a client from fully-resolved {@link Options}. */
    public static Absurd build(Options options) {
        Objects.requireNonNull(options, "options");
        String queueName = Validation.orString(options.queueName(), DEFAULT_QUEUE_NAME);
        Validation.validateQueueName(queueName);

        int maxAttempts = options.defaultMaxAttempts() > 0 ? options.defaultMaxAttempts() : DEFAULT_MAX_ATTEMPTS;

        ObjectMapper mapper = options.objectMapper() != null ? options.objectMapper() : Json.defaultMapper();

        DataSource ds = options.dataSource();
        boolean owns = false;
        if (ds == null) {
            String url = resolveJdbcUrl(options.databaseUrl());
            try {
                PGSimpleDataSource pg = new PGSimpleDataSource();
                pg.setUrl(url);
                ds = pg;
                owns = true;
            } catch (Throwable t) {
                throw new AbsurdException(
                        "failed to construct a Postgres DataSource from URL \"" + url + "\": " + t.getMessage()
                                + " (add org.postgresql:postgresql to your classpath or pass Options.dataSource)",
                        t);
            }
        }
        return new Absurd(ds, owns, mapper, queueName, maxAttempts, options.hooks());
    }

    /** Convenience: {@code Absurd.builder().queueName(...)...} then {@link #build(Options)}. */
    public static Absurd build(java.util.function.Consumer<Options> config) {
        Options o = new Options();
        config.accept(o);
        return build(o);
    }

    // ---- accessors ----------------------------------------------------------

    public DataSource dataSource() { return dataSource; }
    public ObjectMapper objectMapper() { return objectMapper; }
    public String queueName() { return queueName; }

    /** Package-private: the configured hooks (used by the worker). */
    Hooks hooks() { return hooks; }

    // ---- task factories -----------------------------------------------------

    public static <P, R> TaskDefinition<P, R> task(String name, Class<P> paramsType, TaskHandler<P, R> handler) {
        return new TaskDefinition<>(name, paramsType, handler, null);
    }

    public static <P, R> TaskDefinition<P, R> task(String name, Class<P> paramsType, TaskHandler<P, R> handler, TaskOptions options) {
        return new TaskDefinition<>(name, paramsType, handler, options);
    }

    public static <P, R> TaskDefinition<P, R> task(String name, TypeReference<P> paramsType, TaskHandler<P, R> handler) {
        return new TaskDefinition<>(name, paramsType.getType(), handler, null);
    }

    public static <P, R> TaskDefinition<P, R> task(String name, TypeReference<P> paramsType, TaskHandler<P, R> handler, TaskOptions options) {
        return new TaskDefinition<>(name, paramsType.getType(), handler, options);
    }

    // ---- registration -------------------------------------------------------

    public <P, R> void register(TaskDefinition<P, R> definition) {
        String queue = Validation.orString(definition.options().queueName(), queueName);
        queue = Validation.validateQueueName(queue);
        boolean hasDefaultMaxAttempts = definition.options().defaultMaxAttempts() != null;
        int defaultMax = hasDefaultMaxAttempts ? definition.options().defaultMaxAttempts() : 0;
        RegisteredTask registered = new RegisteredTask(
                definition.name(),
                queue,
                hasDefaultMaxAttempts,
                defaultMax,
                definition.options().defaultCancellation(),
                definition.resolveParamsType(this),
                definition.handler());
        registry.put(definition.name(), registered);
    }

    public <P, R> void mustRegister(TaskDefinition<P, R> definition) {
        register(definition);
    }

    RegisteredTask registeredTask(String name) {
        return registry.get(name);
    }

    // ---- queue management ---------------------------------------------------

    public void createQueue(String queueName, CreateQueueOptions options) {
        String validated = Validation.validateQueueName(
                queueName == null || queueName.isEmpty() ? this.queueName : queueName);
        CreateQueueOptions opts = options == null ? CreateQueueOptions.builder() : options;
        QueueStorageMode mode = opts.storageMode() == null ? QueueStorageMode.UNPARTITIONED : opts.storageMode();

        try (Connection c = dataSource.getConnection()) {
            if (mode == QueueStorageMode.UNPARTITIONED) {
                try (PreparedStatement ps = c.prepareStatement("SELECT absurd.create_queue(?)")) {
                    ps.setString(1, validated);
                    ps.execute();
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement("SELECT absurd.create_queue(?, ?)")) {
                    ps.setString(1, validated);
                    ps.setString(2, mode.sqlValue());
                    ps.execute();
                }
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
        setQueuePolicy(validated, opts.policy());
    }

    public void createQueue(String queueName) {
        createQueue(queueName, null);
    }

    public void dropQueue(String queueName) {
        String validated = Validation.validateQueueName(queueName);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT absurd.drop_queue(?)")) {
            ps.setString(1, validated);
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    public List<String> listQueues() {
        List<String> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT queue_name FROM absurd.list_queues()");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
        return out;
    }

    public void setQueuePolicy(String queueName, QueuePolicyOptions options) {
        String validated = Validation.validateQueueName(
                queueName == null || queueName.isEmpty() ? this.queueName : queueName);
        Map<String, Object> payload = new LinkedHashMap<>();
        if (options == null) {
            return;
        }
        if (options.partitionLookahead() != null) payload.put("partition_lookahead", options.partitionLookahead());
        if (options.partitionLookback() != null) payload.put("partition_lookback", options.partitionLookback());
        if (options.cleanupTtl() != null) payload.put("cleanup_ttl", options.cleanupTtl());
        if (options.cleanupLimit() != null) payload.put("cleanup_limit", options.cleanupLimit());
        if (options.detachMode() != null) payload.put("detach_mode", options.detachMode().sqlValue());
        if (options.detachMinAge() != null) payload.put("detach_min_age", options.detachMinAge());
        if (options.defaultPartition() != null) payload.put("default_partition", options.defaultPartition());
        if (payload.isEmpty()) {
            return;
        }
        String json = Json.buildObject(objectMapper, payload);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT absurd.set_queue_policy(?, ?::jsonb)")) {
            ps.setString(1, validated);
            ps.setString(2, json);
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    public QueuePolicy getQueuePolicy(String queueName) {
        String validated = Validation.validateQueueName(
                queueName == null || queueName.isEmpty() ? this.queueName : queueName);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT queue_name, storage_mode, default_partition, "
                             + "partition_lookahead::text, partition_lookback::text, "
                             + "cleanup_ttl::text, cleanup_limit, detach_mode, detach_min_age::text "
                             + "FROM absurd.get_queue_policy(?)")) {
            ps.setString(1, validated);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new QueuePolicy(
                        rs.getString(1),
                        QueueStorageMode.fromSql(rs.getString(2)),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        (Integer) rs.getObject(7),
                        QueueDetachMode.fromSql(rs.getString(8)),
                        rs.getString(9));
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    // ---- events -------------------------------------------------------------

    public void emitEvent(String queueName, String eventName, Object payload) {
        if (eventName == null || eventName.isBlank()) {
            throw new AbsurdException("event name must be a non-empty string");
        }
        String validated = Validation.validateQueueName(queueName);
        String json = Json.toJson(objectMapper, payload);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT absurd.emit_event(?, ?, ?::jsonb)")) {
            ps.setString(1, validated);
            ps.setString(2, eventName);
            ps.setString(3, json);
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    public void emitEvent(String eventName, Object payload) {
        emitEvent(queueName, eventName, payload);
    }

    // ---- spawn --------------------------------------------------------------

    public SpawnResult spawn(String taskName, Object params, SpawnOptions options) {
        SpawnOptions opts = options == null ? SpawnOptions.builder() : options;
        if (hooks.beforeSpawn() != null) {
            opts = hooks.beforeSpawn().apply(taskName, params, opts);
        }
        ResolvedSpawn resolved = resolveSpawn(taskName, opts);
        String paramsJson = Json.toJson(objectMapper, params);
        String optsJson = normalizeSpawnOptions(resolved.maxAttempts, resolved.cancellation, opts);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT task_id, run_id, attempt, created FROM absurd.spawn_task(?, ?, ?::jsonb, ?::jsonb)")) {
            ps.setString(1, resolved.queueName);
            ps.setString(2, taskName);
            ps.setString(3, paramsJson);
            ps.setString(4, optsJson);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new AbsurdException("spawn_task returned no row");
                }
                String taskId = rs.getString(1);
                String runId = rs.getString(2);
                boolean runIdNull = rs.wasNull();
                int attempt = rs.getInt(3);
                boolean attemptNull = rs.wasNull();
                boolean created = rs.getBoolean(4);
                return new SpawnResult(taskId, runIdNull ? null : runId, attemptNull ? 0 : attempt, created);
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    public SpawnResult spawn(String taskName, Object params) {
        return spawn(taskName, params, null);
    }

    private record ResolvedSpawn(String queueName, int maxAttempts, CancellationPolicy cancellation) {}

    private ResolvedSpawn resolveSpawn(String taskName, SpawnOptions opts) {
        String queue = queueName;
        int maxAttempts = defaultMaxAttempts;
        CancellationPolicy cancellation = null;

        RegisteredTask registration = registry.get(taskName);
        if (registration != null) {
            queue = registration.queueName;
            if (opts.queueName() != null && !opts.queueName().isEmpty() && !opts.queueName().equals(queue)) {
                throw new AbsurdException("task \"" + taskName + "\" is registered for queue \""
                        + queue + "\" but spawn requested queue \"" + opts.queueName() + "\"");
            }
            if (registration.hasDefaultMaxAttempts) {
                maxAttempts = registration.defaultMaxAttempts;
            }
            cancellation = cloneCancellation(registration.defaultCancellation);
        } else {
            if (opts.queueName() == null || opts.queueName().isEmpty()) {
                throw new AbsurdException("task \"" + taskName + "\" is not registered. "
                        + "Provide SpawnOptions.queueName when spawning unregistered tasks.");
            }
            queue = opts.queueName();
        }

        if (opts.maxAttempts() != null && opts.maxAttempts() > 0) {
            maxAttempts = opts.maxAttempts();
        }
        if (opts.cancellation() != null) {
            cancellation = opts.cancellation();
        }
        return new ResolvedSpawn(Validation.validateQueueName(queue), maxAttempts, cancellation);
    }

    private String normalizeSpawnOptions(int maxAttempts, CancellationPolicy cancellation, SpawnOptions opts) {
        Map<String, Object> normalized = new LinkedHashMap<>();
        normalized.put("max_attempts", maxAttempts);
        if (opts.headers() != null && !opts.headers().isEmpty()) {
            normalized.put("headers", opts.headers());
        }
        if (opts.retryStrategy() != null) {
            Map<String, Object> retry = new LinkedHashMap<>();
            retry.put("kind", opts.retryStrategy().kind());
            if (opts.retryStrategy().baseSeconds() != null) retry.put("base_seconds", opts.retryStrategy().baseSeconds());
            if (opts.retryStrategy().factor() != null) retry.put("factor", opts.retryStrategy().factor());
            if (opts.retryStrategy().maxSeconds() != null) retry.put("max_seconds", opts.retryStrategy().maxSeconds());
            normalized.put("retry_strategy", retry);
        }
        if (cancellation != null) {
            Map<String, Object> canc = new LinkedHashMap<>();
            if (cancellation.maxDurationSeconds() != null) canc.put("max_duration", cancellation.maxDurationSeconds());
            if (cancellation.maxDelaySeconds() != null) canc.put("max_delay", cancellation.maxDelaySeconds());
            if (!canc.isEmpty()) {
                normalized.put("cancellation", canc);
            }
        }
        if (opts.idempotencyKey() != null && !opts.idempotencyKey().isEmpty()) {
            normalized.put("idempotency_key", opts.idempotencyKey());
        }
        return Json.buildObject(objectMapper, normalized);
    }

    // ---- task results -------------------------------------------------------

    public TaskResultSnapshot fetchTaskResult(String queueName, String taskID) {
        String validated = Validation.validateQueueName(queueName);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT state, result, failure_reason FROM absurd.get_task_result(?, ?)")) {
            ps.setString(1, validated);
            ps.setObject(2, UUID.fromString(taskID));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String state = rs.getString(1);
                String result = rs.getString(2);
                boolean resultNull = rs.wasNull();
                String failure = rs.getString(3);
                boolean failureNull = rs.wasNull();
                return new TaskResultSnapshot(
                        TaskResultState.fromSql(state),
                        resultNull ? null : Json.parse(objectMapper, result),
                        failureNull ? null : Json.parse(objectMapper, failure));
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    public TaskResultSnapshot fetchTaskResult(String taskID) {
        return fetchTaskResult(queueName, taskID);
    }

    public TaskResultSnapshot awaitTaskResult(String queueName, String taskID, AwaitTaskResultOptions options) {
        AwaitTaskResultOptions opts = options == null ? AwaitTaskResultOptions.builder() : options;
        String validated = Validation.validateQueueName(queueName);
        return awaitWithBackoff(opts.timeout(), () -> fetchTaskResult(validated, taskID), taskID, () -> {});
    }

    public TaskResultSnapshot awaitTaskResult(String taskID, AwaitTaskResultOptions options) {
        return awaitTaskResult(queueName, taskID, options);
    }

    // ---- retry / cancel -----------------------------------------------------

    public SpawnResult retryTask(String queueName, String taskID, RetryTaskOptions options) {
        String validated = Validation.validateQueueName(queueName);
        RetryTaskOptions opts = options == null ? RetryTaskOptions.builder() : options;
        Map<String, Object> payload = new LinkedHashMap<>();
        if (opts.maxAttempts() != null) {
            payload.put("max_attempts", opts.maxAttempts());
        }
        if (opts.spawnNew()) {
            payload.put("spawn_new", true);
        }
        String json = Json.buildObject(objectMapper, payload);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT task_id, run_id, attempt, created FROM absurd.retry_task(?, ?, ?::jsonb)")) {
            ps.setString(1, validated);
            ps.setObject(2, UUID.fromString(taskID));
            ps.setString(3, json);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new AbsurdException("retry_task returned no row");
                }
                return new SpawnResult(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getBoolean(4));
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    public SpawnResult retryTask(String taskID, RetryTaskOptions options) {
        return retryTask(queueName, taskID, options);
    }

    public void cancelTask(String queueName, String taskID) {
        String validated = Validation.validateQueueName(queueName);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT absurd.cancel_task(?, ?)")) {
            ps.setString(1, validated);
            ps.setObject(2, UUID.fromString(taskID));
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    public void cancelTask(String taskID) {
        cancelTask(queueName, taskID);
    }

    // ---- worker -------------------------------------------------------------

    /** Processes a single batch of claimed tasks and returns. */
    public void workBatch(WorkBatchOptions options) {
        worker.workBatch(options == null ? WorkBatchOptions.builder() : options);
    }

    /**
     * Runs a continuous worker loop until the thread is interrupted.  Honors
     * concurrency, poll interval, and lease watchdog behavior from
     * {@link WorkerOptions}.
     */
    public void runWorker(WorkerOptions options) {
        worker.runWorker(options == null ? WorkerOptions.builder() : options);
    }

    public void runWorker() {
        runWorker(WorkerOptions.builder());
    }

    // ---- close --------------------------------------------------------------

    @Override
    public void close() {
        if (ownsDataSource && dataSource instanceof AutoCloseable ac) {
            try {
                ac.close();
            } catch (Exception e) {
                LOG.warn("failed to close owned DataSource: {}", e.getMessage());
            }
        }
    }

    // ---- package-private execution helpers ----------------------------------

    void completeRun(String queueName, String runID, Object result) {
        String json = Json.toJson(objectMapper, result);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT absurd.complete_run(?, ?, ?::jsonb)")) {
            ps.setString(1, queueName);
            ps.setObject(2, UUID.fromString(runID));
            ps.setString(3, json);
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    void failRun(String queueName, String runID, Throwable error) {
        Map<String, Object> reason = new LinkedHashMap<>();
        reason.put("name", error.getClass().getName());
        reason.put("message", error.getMessage() == null ? "" : error.getMessage());
        reason.put("traceback", stackTraceString(error));
        String json = Json.toJson(objectMapper, reason);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT absurd.fail_run(?, ?, ?::jsonb, NULL)")) {
            ps.setString(1, queueName);
            ps.setObject(2, UUID.fromString(runID));
            ps.setString(3, json);
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    List<ClaimedTask> claimTasks(WorkBatchOptions options) {
        WorkBatchOptions opts = normalizeBatch(options);
        List<ClaimedTask> tasks = new ArrayList<>();
        int claimSeconds = Validation.durationSecondsOrDefault(opts.claimTimeout(), DEFAULT_CLAIM_TIMEOUT);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT run_id, task_id, attempt, task_name, params, headers, wake_event, event_payload "
                             + "FROM absurd.claim_task(?, ?, ?, ?)")) {
            ps.setString(1, queueName);
            ps.setString(2, opts.workerId());
            ps.setInt(3, claimSeconds);
            ps.setInt(4, opts.batchSize());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String wakeEvent = rs.getString(7);
                    boolean wakeNull = rs.wasNull();
                    tasks.add(new ClaimedTask(
                            rs.getString(1),
                            rs.getString(2),
                            rs.getInt(3),
                            rs.getString(4),
                            Json.parse(objectMapper, rs.getString(5)),
                            Json.parse(objectMapper, rs.getString(6)),
                            wakeNull ? null : wakeEvent,
                            Json.parse(objectMapper, rs.getString(8))));
                }
            }
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
        return tasks;
    }

    void deferClaimedRun(String runID, java.time.Duration delay) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT absurd.schedule_run(?, ?, absurd.current_time() + make_interval(secs => ?))")) {
            ps.setString(1, queueName);
            ps.setObject(2, UUID.fromString(runID));
            ps.setInt(3, Validation.durationSeconds(delay));
            ps.execute();
        } catch (Throwable t) {
            throw SqlErrors.map(t);
        }
    }

    private WorkBatchOptions normalizeBatch(WorkBatchOptions o) {
        WorkBatchOptions copy = WorkBatchOptions.builder();
        copy.workerId(Validation.orString(o.workerId(), "worker"));
        copy.claimTimeout(Validation.positiveOr(o.claimTimeout(), DEFAULT_CLAIM_TIMEOUT));
        copy.batchSize(Validation.positiveOr(o.batchSize(), 1));
        return copy;
    }

    // ---- static helpers -----------------------------------------------------

    /**
     * Polls {@code fetch} with exponential backoff until it returns a terminal
     * snapshot or the timeout elapses.  {@code beforeSleep} runs between polls
     * (used to heartbeat an owning run).
     */
    static TaskResultSnapshot awaitWithBackoff(java.time.Duration timeout,
                                               Supplier<TaskResultSnapshot> fetch,
                                               String taskID,
                                               Runnable beforeSleep) {
        java.time.Duration delay = INITIAL_BACKOFF;
        long start = System.nanoTime();
        while (true) {
            TaskResultSnapshot snapshot = fetch.get();
            if (snapshot == null) {
                throw new AbsurdException("task not found: " + taskID);
            }
            if (snapshot.isTerminal()) {
                return snapshot;
            }
            if (timeout != null && !timeout.isNegative() && !timeout.isZero()) {
                long elapsedMs = (System.nanoTime() - start) / 1_000_000;
                if (elapsedMs >= timeout.toMillis()) {
                    throw new AbsurdTimeoutException("timed out waiting for task \"" + taskID + "\"");
                }
            } else if (timeout != null) {
                // A non-positive (negative or zero) timeout means "fail fast":
                // don't poll, return the timeout error immediately.
                throw new AbsurdTimeoutException("timed out waiting for task \"" + taskID + "\"");
            }
            beforeSleep.run();
            java.time.Duration wait = delay;
            if (timeout != null && !timeout.isNegative() && !timeout.isZero()) {
                long elapsedMs = (System.nanoTime() - start) / 1_000_000;
                long remainingMs = timeout.toMillis() - elapsedMs;
                if (remainingMs <= 0) {
                    throw new AbsurdTimeoutException("timed out waiting for task \"" + taskID + "\"");
                }
                if (wait.toMillis() > remainingMs) {
                    wait = java.time.Duration.ofMillis(remainingMs);
                }
            }
            try {
                Thread.sleep(wait.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AbsurdException("interrupted while awaiting task \"" + taskID + "\"", e);
            }
            if (delay.compareTo(MAX_BACKOFF) < 0) {
                delay = delay.multipliedBy(2);
                if (delay.compareTo(MAX_BACKOFF) > 0) {
                    delay = MAX_BACKOFF;
                }
            }
        }
    }

    static String resolveJdbcUrl(String explicit) {
        String url = explicit;
        if (url == null || url.isEmpty()) {
            url = System.getenv("ABSURD_DATABASE_URL");
        }
        if (url == null || url.isEmpty()) {
            String pgdb = System.getenv("PGDATABASE");
            if (pgdb != null && !pgdb.isEmpty()) {
                url = "jdbc:postgresql://localhost/" + pgdb;
            }
        }
        if (url == null || url.isEmpty()) {
            url = "jdbc:postgresql://localhost/absurd";
        }
        // Accept Go/libpq-style URLs (postgres:// or postgresql://) and rewrite to JDBC.
        if (url.startsWith("postgresql://")) {
            url = "jdbc:postgresql://" + url.substring("postgresql://".length());
        } else if (url.startsWith("postgres://")) {
            url = "jdbc:postgresql://" + url.substring("postgres://".length());
        }
        // Accept bare "dbname=foo" style DSNs.
        if (!url.startsWith("jdbc:") && url.contains("=") && !url.contains("://")) {
            String name = extractDsnValue(url, "dbname");
            if (name != null) {
                url = "jdbc:postgresql://localhost/" + name;
            }
        }
        return url;
    }

    private static String extractDsnValue(String dsn, String key) {
        for (String pair : dsn.split(" ")) {
            int i = pair.indexOf('=');
            if (i > 0 && pair.substring(0, i).trim().equals(key)) {
                return pair.substring(i + 1).trim();
            }
        }
        return null;
    }

    private static CancellationPolicy cloneCancellation(CancellationPolicy policy) {
        if (policy == null) {
            return null;
        }
        return policy.copy();
    }

    private static String stackTraceString(Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(sw));
        return sw.toString();
    }

    // ---- registered task record ---------------------------------------------

    static final class RegisteredTask {
        final String name;
        final String queueName;
        final boolean hasDefaultMaxAttempts;
        final int defaultMaxAttempts;
        final CancellationPolicy defaultCancellation;
        final com.fasterxml.jackson.databind.JavaType paramsType;
        final TaskHandler<Object, Object> handler;

        @SuppressWarnings({"rawtypes", "unchecked"})
        RegisteredTask(String name, String queueName, boolean hasDefaultMaxAttempts, int defaultMaxAttempts,
                       CancellationPolicy defaultCancellation,
                       com.fasterxml.jackson.databind.JavaType paramsType,
                       TaskHandler handler) {
            this.name = name;
            this.queueName = queueName;
            this.hasDefaultMaxAttempts = hasDefaultMaxAttempts;
            this.defaultMaxAttempts = defaultMaxAttempts;
            this.defaultCancellation = defaultCancellation;
            this.paramsType = paramsType;
            this.handler = (TaskHandler<Object, Object>) handler;
        }
    }
}
