package dev.earendilworks.absurd;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import dev.earendilworks.absurd.Absurd;
import dev.earendilworks.absurd.AbsurdException;
import dev.earendilworks.absurd.CancelledException;
import dev.earendilworks.absurd.FailedRunException;
import dev.earendilworks.absurd.SuspendException;
import dev.earendilworks.absurd.TaskContext;
import dev.earendilworks.absurd.TaskHandler;
import dev.earendilworks.absurd.WorkBatchOptions;
import dev.earendilworks.absurd.WorkerOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * The worker loop: claims tasks, runs registered handlers, persists results or
 * failures, and manages lease watchdogs.  Package-private; accessed via
 * {@link Absurd#runWorker} / {@link Absurd#workBatch}.
 */
public final class Worker {

    private static final Logger LOG = LoggerFactory.getLogger(Worker.class);
    private static final Duration UNKNOWN_TASK_DEFER_BASE = Duration.ofSeconds(15);
    private static final Duration UNKNOWN_TASK_DEFER_JITTER = Duration.ofSeconds(15);
    private static final Duration DEFAULT_POLL_INTERVAL = Duration.ofMillis(250);

    private final Absurd client;
    private final ScheduledExecutorService scheduler =
            Executors.newScheduledThreadPool(1, r -> {
                Thread t = new Thread(r, "absurd-lease-watchdog");
                t.setDaemon(true);
                return t;
            });

    public Worker(Absurd client) {
        this.client = Objects.requireNonNull(client);
    }

    // ---- single batch -------------------------------------------------------

    public void workBatch(WorkBatchOptions options) {
        WorkBatchOptions opts = normalize(options);
        List<ClaimedTask> tasks = client.claimTasks(opts);
        for (ClaimedTask task : tasks) {
            executeTask(task, opts.claimTimeout(), true);
        }
    }

    // ---- continuous loop ----------------------------------------------------

    public void runWorker(WorkerOptions options) {
        WorkerOptions opts = options == null ? WorkerOptions.builder() : options;
        String workerId = resolveWorkerId(opts.workerId());
        int concurrency = Math.max(1, opts.concurrency());
        Duration pollInterval = opts.pollInterval() == null || opts.pollInterval().isZero() || opts.pollInterval().isNegative()
                ? DEFAULT_POLL_INTERVAL : opts.pollInterval();
        Consumer<Throwable> onError = opts.onError() != null ? opts.onError()
                : t -> LOG.warn("worker error: {}", t.toString());
        boolean fatalOnLeaseTimeout = opts.fatalOnLeaseTimeout() == null || opts.fatalOnLeaseTimeout();

        ThreadPoolExecutor executor = (ThreadPoolExecutor) Executors.newFixedThreadPool(concurrency, r -> {
            Thread t = new Thread(r, "absurd-worker");
            t.setDaemon(false);
            return t;
        });
        Semaphore sem = new Semaphore(concurrency);
        Duration claimTimeout = opts.claimTimeout() == null || opts.claimTimeout().isZero() || opts.claimTimeout().isNegative()
                ? Absurd.DEFAULT_CLAIM_TIMEOUT : opts.claimTimeout();
        int batchSize = Math.max(1, opts.batchSize());

        try {
            while (!Thread.currentThread().isInterrupted()) {
                int want = Math.min(Math.max(1, batchSize), concurrency);
                int acquired = 0;
                for (int i = 0; i < want; i++) {
                    if (sem.tryAcquire()) {
                        acquired++;
                    } else {
                        break;
                    }
                }
                if (acquired == 0) {
                    try {
                        if (!sem.tryAcquire(pollInterval.toMillis(), TimeUnit.MILLISECONDS)) {
                            continue;
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    acquired = 1;
                }

                WorkBatchOptions batch = WorkBatchOptions.builder()
                        .workerId(workerId)
                        .claimTimeout(claimTimeout)
                        .batchSize(acquired);

                List<ClaimedTask> tasks;
                try {
                    tasks = client.claimTasks(batch);
                } catch (Throwable t) {
                    release(sem, acquired);
                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    onError.accept(t);
                    sleep(pollInterval);
                    continue;
                }

                if (tasks.isEmpty()) {
                    release(sem, acquired);
                    sleep(pollInterval);
                    continue;
                }

                int extra = acquired - tasks.size();
                if (extra > 0) {
                    release(sem, extra);
                }

                for (ClaimedTask task : tasks) {
                    final Duration ct = claimTimeout;
                    executor.submit(() -> {
                        try {
                            executeTask(task, ct, fatalOnLeaseTimeout);
                        } catch (Throwable t) {
                            if (!isSwallowable(t)) {
                                onError.accept(t);
                            }
                        } finally {
                            sem.release();
                        }
                    });
                }
            }
        } finally {
            // Stop accepting new work and let in-flight tasks finish (drain),
            // mirroring the Go worker's context-cancellation semantics.
            executor.shutdown();
            try {
                // Clear any pending interrupt so the drain wait isn't cut short
                // by the very signal that asked us to shut down.
                Thread.interrupted();
                if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                    executor.awaitTermination(5, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                executor.shutdownNow();
            }
        }
    }

    // ---- task execution -----------------------------------------------------

    private void executeTask(ClaimedTask task, Duration claimTimeout, boolean fatalOnLeaseTimeout) {
        Duration lease = normalizeLease(claimTimeout);
        LeaseWatchdog watchdog = new LeaseWatchdog(scheduler, task.taskName, task.taskId, fatalOnLeaseTimeout);
        watchdog.schedule(lease);
        try {
            Absurd.RegisteredTask registration = client.registeredTask(task.taskName);
            if (registration == null) {
                Duration delay = unknownTaskDeferDelay(task.runId);
                try {
                    client.deferClaimedRun(task.runId, delay);
                    LOG.info("[absurd] claimed unknown task \"{}\" ({}); deferred run {} by {}",
                            task.taskName, task.taskId, task.runId, delay);
                } catch (Throwable deferErr) {
                    LOG.warn("[absurd] failed to defer unknown task \"{}\" ({}): {}",
                            task.taskName, task.taskId, deferErr.toString());
                    AbsurdException wrapped = new AbsurdException(
                            "failed to defer unknown task \"" + task.taskName + "\" (" + task.taskId + ")", deferErr);
                    try {
                        client.failRun(client.queueName(), task.runId, wrapped);
                    } catch (Throwable failErr) {
                        if (!isSwallowable(failErr)) {
                            throw failErr;
                        }
                    }
                }
                return;
            }

            if (!registration.queueName.equals(client.queueName())) {
                AbsurdException err = new AbsurdException("misconfigured task \"" + task.taskName + "\" (queue mismatch)");
                LOG.warn("[absurd] {}", err.getMessage());
                try {
                    client.failRun(client.queueName(), task.runId, err);
                } catch (Throwable failErr) {
                    if (!isSwallowable(failErr)) {
                        throw failErr;
                    }
                }
                return;
            }

            TaskContext ctx;
            Object result;
            try {
                ctx = new TaskContext(client, registration.queueName, task, lease, watchdog::schedule);
                ctx.primeCheckpointCache();
                final Object params = convertParams(registration.paramsType, task.params);
                if (client.objectMapper() == null) {
                    throw new AbsurdException("object mapper not initialized");
                }
                result = runHandler(registration.handler, ctx, params);
            } catch (SuspendException | CancelledException | FailedRunException swallow) {
                return; // not a failure
            } catch (Throwable t) {
                LOG.warn("[absurd] task execution failed: {}", t.toString());
                try {
                    client.failRun(client.queueName(), task.runId, t);
                } catch (Throwable failErr) {
                    if (!isSwallowable(failErr)) {
                        throw failErr;
                    }
                }
                return;
            }

            try {
                client.completeRun(client.queueName(), task.runId, result);
            } catch (Throwable t) {
                if (!isSwallowable(t)) {
                    throw t;
                }
            }
        } finally {
            watchdog.stop();
        }
    }

    private Object runHandler(TaskHandler<Object, Object> handler, TaskContext ctx, Object params) throws Throwable {
        Hooks.WrapTaskExecution wrap = client.hooks().wrapTaskExecution();
        if (wrap == null) {
            return handler.handle(ctx, params);
        }
        return wrap.apply(ctx, () -> {
            try {
                return handler.handle(ctx, params);
            } catch (Throwable t) {
                if (t instanceof RuntimeException r) {
                    throw r;
                }
                if (t instanceof Error e) {
                    throw e;
                }
                throw new AbsurdException(
                        t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(), t);
            }
        });
    }

    private Object convertParams(JavaType paramsType, JsonNode params) {
        JsonNode node = (params == null) ? NullNode.getInstance() : params;
        return Json.convert(client.objectMapper(), node, paramsType);
    }

    // ---- helpers ------------------------------------------------------------

    private WorkBatchOptions normalize(WorkBatchOptions o) {
        return WorkBatchOptions.builder()
                .workerId(o.workerId() == null || o.workerId().isEmpty() ? "worker" : o.workerId())
                .claimTimeout(o.claimTimeout() == null || o.claimTimeout().isZero() || o.claimTimeout().isNegative()
                        ? Absurd.DEFAULT_CLAIM_TIMEOUT : o.claimTimeout())
                .batchSize(Math.max(1, o.batchSize()));
    }

    private Duration normalizeLease(Duration d) {
        int seconds = Validation.durationSecondsOrDefault(d, Absurd.DEFAULT_CLAIM_TIMEOUT);
        return seconds <= 0 ? Duration.ZERO : Duration.ofSeconds(seconds);
    }

    private static void release(Semaphore sem, int n) {
        for (int i = 0; i < n; i++) {
            sem.release();
        }
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean isSwallowable(Throwable t) {
        if (t instanceof CancelledException || t instanceof FailedRunException) {
            return true;
        }
        return SqlErrors.isTerminalState(t);
    }

    private static String resolveWorkerId(String configured) {
        if (configured != null && !configured.isEmpty()) {
            return configured;
        }
        String host;
        try {
            host = java.net.InetAddress.getLocalHost().getHostName();
        } catch (Throwable t) {
            host = "localhost";
        }
        return host + ":" + ProcessHandle.current().pid();
    }

    private static Duration unknownTaskDeferDelay(String runId) {
        if (UNKNOWN_TASK_DEFER_JITTER.isZero() || UNKNOWN_TASK_DEFER_JITTER.isNegative()) {
            return UNKNOWN_TASK_DEFER_BASE;
        }
        int hash = runId == null ? 0 : runId.hashCode();
        int maxJitter = (int) UNKNOWN_TASK_DEFER_JITTER.getSeconds();
        long jitter = Math.floorMod(hash, maxJitter + 1);
        return UNKNOWN_TASK_DEFER_BASE.plusSeconds(jitter);
    }

    // ---- lease watchdog -----------------------------------------------------

    private static final class LeaseWatchdog {
        private final ScheduledExecutorService scheduler;
        private final String label;
        private final boolean fatalOnLeaseTimeout;
        private final AtomicLong epoch = new AtomicLong();
        private volatile ScheduledFuture<?> warn;
        private volatile ScheduledFuture<?> fatal;
        private volatile boolean stopped;

        LeaseWatchdog(ScheduledExecutorService scheduler, String taskName, String taskID, boolean fatalOnLeaseTimeout) {
            this.scheduler = scheduler;
            this.label = taskName + " (" + taskID + ")";
            this.fatalOnLeaseTimeout = fatalOnLeaseTimeout;
        }

        void schedule(Duration lease) {
            if (lease == null || lease.isZero() || lease.isNegative()) {
                return;
            }
            long myEpoch = epoch.incrementAndGet();
            cancel(warn);
            cancel(fatal);
            if (stopped) {
                return;
            }
            warn = scheduler.schedule(() -> {
                if (stopped || epoch.get() != myEpoch) {
                    return;
                }
                LOG.warn("[absurd] task {} exceeded claim timeout of {}", label, lease);
            }, lease.toMillis(), TimeUnit.MILLISECONDS);
            if (!fatalOnLeaseTimeout) {
                return;
            }
            fatal = scheduler.schedule(() -> {
                if (stopped || epoch.get() != myEpoch) {
                    return;
                }
                LOG.error("[absurd] task {} exceeded claim timeout of {} by more than 100%; terminating process",
                        label, lease);
                System.exit(1);
            }, lease.multipliedBy(2).toMillis(), TimeUnit.MILLISECONDS);
        }

        void stop() {
            stopped = true;
            epoch.incrementAndGet();
            cancel(warn);
            cancel(fatal);
        }

        private static void cancel(ScheduledFuture<?> f) {
            if (f != null) {
                f.cancel(false);
            }
        }
    }
}
