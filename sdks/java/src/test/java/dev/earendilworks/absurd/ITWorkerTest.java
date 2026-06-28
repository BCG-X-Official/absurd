package dev.earendilworks.absurd;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Port of {@code sdks/go/tests/absurd_test.go}, method-for-method, to JUnit 5.
 * Mirrors the Go worker / workBatch / awaitEvent scenarios through the Java SDK.
 */
@Timeout(60)
class ITWorkerTest extends AbstractAbsurdIT {

    // mirrors TestWorkBatchProcessesTaskAndPreservesTaskContext
    @Test
    void workBatchProcessesTaskAndPreservesTaskContext() {
        String queue = randomQueue("java_sdk");
        int[] stepCalls = {0};
        boolean[] derivedFound = {false};
        try (Absurd client = newClient(queue)) {
            client.register(Absurd.task("send-welcome",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        assertEquals(queue, ctx.queueName());

                        Map<String, Integer> profile = ctx.step("load-profile",
                                new TypeReference<Map<String, Integer>>() {},
                                () -> {
                                    stepCalls[0]++;
                                    derivedFound[0] = ctx.taskID() != null;
                                    return Map.of("user_id", ((Number) params.get("user_id")).intValue());
                                });

                        StepHandle<Map<String, Object>> audit = ctx.beginStep(
                                "audit", new TypeReference<Map<String, Object>>() {});
                        if (!audit.done()) {
                            audit.complete(Map.of("ok", true));
                        }

                        return Map.of("status", "sent", "user_id", profile.get("user_id"));
                    }));

            SpawnResult spawned = client.spawn("send-welcome", Map.of("user_id", 42));
            client.workBatch(WorkBatchOptions.builder().workerId("sync-worker").build());

            TaskResultSnapshot snapshot = client.fetchTaskResult(queue, spawned.taskId());
            assertNotNull(snapshot);
            assertEquals(TaskResultState.COMPLETED, snapshot.state());
            assertEquals("sent", snapshot.result().get("status").asText());
            assertEquals(42, snapshot.result().get("user_id").asInt());
            assertEquals(1, stepCalls[0]);
            assertTrue(derivedFound[0], "expected task context to be available inside the step");
        }
    }

    // mirrors TestQuickstartStyleAwaitEventFlow
    @Test
    void quickstartStyleAwaitEventFlow() {
        String queue = randomQueue("java_quickstart");
        try (Absurd client = newClient(queue)) {
            client.register(Absurd.task("provision-user",
                    new TypeReference<Map<String, String>>() {},
                    (ctx, params) -> {
                        ctx.step("create-user-record",
                                new TypeReference<Map<String, String>>() {},
                                () -> Map.of("user_id", params.get("user_id"), "email", params.get("email")));

                        StepHandle<Map<String, Object>> outage = ctx.beginStep(
                                "demo-transient-outage", new TypeReference<Map<String, Object>>() {});
                        if (!outage.done()) {
                            outage.complete(Map.of("simulated", false));
                        }

                        String eventName = "user-activated:" + params.get("user_id");
                        Instant activatedAt = ctx.awaitEvent(eventName,
                                new TypeReference<Instant>() {},
                                AwaitEventOptions.builder().timeout(Duration.ofHours(1)));
                        return Map.of(
                                "user_id", ctx.taskID(),
                                "email", params.get("email"),
                                "status", "active",
                                "activated_at", activatedAt.toString());
                    },
                    TaskOptions.builder().defaultMaxAttempts(2)));

            SpawnResult spawned = client.spawn("provision-user",
                    Map.of("user_id", "alice", "email", "alice@example.com"));
            client.workBatch(WorkBatchOptions.builder().workerId("waiter").build());

            TaskResultSnapshot sleeping = client.fetchTaskResult(queue, spawned.taskId());
            assertNotNull(sleeping);
            assertEquals(TaskResultState.SLEEPING, sleeping.state());

            Instant activatedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
            client.emitEvent(queue, "user-activated:alice", activatedAt);
            client.workBatch(WorkBatchOptions.builder().workerId("waiter").build());

            TaskResultSnapshot done = client.awaitTaskResult(queue, spawned.taskId(),
                    AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(5)));
            assertEquals(TaskResultState.COMPLETED, done.state());
            assertEquals("alice@example.com", done.result().get("email").asText());
            assertEquals("active", done.result().get("status").asText());
            assertEquals(activatedAt.toString(), done.result().get("activated_at").asText());
        }
    }

    // mirrors TestRunWorkerAndAwaitTaskResult
    @Test
    void runWorkerAndAwaitTaskResult() throws Exception {
        String queue = randomQueue("java_worker");
        try (Absurd client = newClient(queue)) {
            client.register(Absurd.task("double",
                    new TypeReference<Map<String, Integer>>() {},
                    (ctx, params) -> {
                        int value = ctx.step("double", new TypeReference<Integer>() {},
                                () -> params.get("value") * 2);
                        return Map.of("processed", value);
                    }));

            Thread worker = new Thread(null,
                    () -> client.runWorker(WorkerOptions.builder()
                            .workerId("bg-worker")
                            .concurrency(2)
                            .pollInterval(Duration.ofMillis(50))
                            .fatalOnLeaseTimeout(false)
                            .build()),
                    "absurd-worker", 1 << 20);
            worker.start();
            try {
                SpawnResult spawned = client.spawn("double", Map.of("value", 21));
                TaskResultSnapshot snapshot = client.awaitTaskResult(queue, spawned.taskId(),
                        AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(10)));
                assertEquals(TaskResultState.COMPLETED, snapshot.state());
                assertEquals(42, snapshot.result().get("processed").asInt());
            } finally {
                worker.interrupt();
                worker.join(Duration.ofSeconds(10).toMillis());
                assertFalse(worker.isAlive(), "worker thread should have stopped");
            }
        }
    }

    // mirrors TestAwaitTaskResultNegativeTimeoutTimesOutImmediately
    @Test
    void awaitTaskResultNegativeTimeoutTimesOutImmediately() {
        String queue = randomQueue("java_negative_task_timeout");
        try (Absurd client = newClient(queue)) {
            client.register(Absurd.task("pending",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> Map.of("ok", true)));

            SpawnResult spawned = client.spawn("pending", null);

            long startedAt = System.nanoTime();
            AbsurdTimeoutException err = expectTimeout(() -> client.awaitTaskResult(queue, spawned.taskId(),
                    AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(-1))));
            assertNotNull(err);
            long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;
            assertTrue(elapsedMs <= 500, "negative timeout should fail fast, took " + elapsedMs + "ms");
        }
    }

    // mirrors TestAwaitEventNegativeTimeoutDoesNotSleepForever
    @Test
    void awaitEventNegativeTimeoutDoesNotSleepForever() {
        String queue = randomQueue("java_negative_event_timeout");
        try (Absurd client = newClient(queue)) {
            client.register(Absurd.task("wait-negative-timeout",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        try {
                            ctx.awaitEvent("never-emitted",
                                    new TypeReference<Map<String, Object>>() {},
                                    AwaitEventOptions.builder().timeout(Duration.ofSeconds(-1)));
                            return Map.of("timed_out", false);
                        } catch (AbsurdTimeoutException e) {
                            return Map.of("timed_out", true);
                        }
                    }));

            SpawnResult spawned = client.spawn("wait-negative-timeout", null);
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());

            TaskResultSnapshot snapshot = client.awaitTaskResult(queue, spawned.taskId(),
                    AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(5)));
            assertEquals(TaskResultState.COMPLETED, snapshot.state());
            assertTrue(snapshot.result().get("timed_out").asBoolean(), "expected timeout result: " + snapshot.result());
        }
    }

    // mirrors TestRunWorkerRecoversTaskPanics
    @Test
    void runWorkerRecoversTaskPanics() throws Exception {
        String queue = randomQueue("java_worker_panic");
        try (Absurd client = newClient(queue)) {
            client.register(Absurd.task("panic-task",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> { throw new RuntimeException("boom"); },
                    TaskOptions.builder().defaultMaxAttempts(1)));
            client.register(Absurd.task("ok-task",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> Map.of("ok", true),
                    TaskOptions.builder().defaultMaxAttempts(1)));

            Thread worker = new Thread(null,
                    () -> client.runWorker(WorkerOptions.builder()
                            .workerId("panic-worker")
                            .concurrency(1)
                            .pollInterval(Duration.ofMillis(25))
                            .fatalOnLeaseTimeout(false)
                            .build()),
                    "absurd-worker", 1 << 20);
            worker.start();
            try {
                SpawnResult panicked = client.spawn("panic-task", null);
                TaskResultSnapshot panicSnapshot = client.awaitTaskResult(queue, panicked.taskId(),
                        AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(10)));
                assertEquals(TaskResultState.FAILED, panicSnapshot.state());

                try (Connection c = openConnection()) {
                    JsonNode failure = fetchFailure(c, queue, panicked.runId());
                    assertTrue(failure.get("message").asText().contains("boom"),
                            "unexpected panic failure: " + failure);
                }

                assertTrue(worker.isAlive(), "worker should still be running after a task panic");

                SpawnResult ok = client.spawn("ok-task", null);
                TaskResultSnapshot okSnapshot = client.awaitTaskResult(queue, ok.taskId(),
                        AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(10)));
                assertEquals(TaskResultState.COMPLETED, okSnapshot.state());
            } finally {
                worker.interrupt();
                worker.join(Duration.ofSeconds(10).toMillis());
                assertFalse(worker.isAlive(), "worker thread should have stopped");
            }
        }
    }

    // mirrors TestRunWorkerShutdownDrainsClaimedTasks
    @Test
    void runWorkerShutdownDrainsClaimedTasks() throws Exception {
        String queue = randomQueue("java_worker_shutdown");
        try (Absurd client = newClient(queue)) {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);

            client.register(Absurd.task("slow-task",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        started.countDown();
                        assertTrue(release.await(15, TimeUnit.SECONDS), "release latch was never counted down");
                        return "done";
                    },
                    TaskOptions.builder().defaultMaxAttempts(1)));

            Thread worker = new Thread(null,
                    () -> client.runWorker(WorkerOptions.builder()
                            .workerId("shutdown-worker")
                            .concurrency(1)
                            .pollInterval(Duration.ofMillis(25))
                            .claimTimeout(Duration.ofSeconds(120))
                            .fatalOnLeaseTimeout(false)
                            .build()),
                    "absurd-worker", 1 << 20);
            worker.start();
            try {
                SpawnResult spawned = client.spawn("slow-task", null);
                assertTrue(started.await(5, TimeUnit.SECONDS), "timed out waiting for slow-task to start");

                worker.interrupt();
                // The worker must NOT exit while the in-flight task is still running.
                Thread.sleep(250);
                assertTrue(worker.isAlive(), "worker exited before draining the active task");

                release.countDown();

                long joinDeadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
                while (worker.isAlive() && System.nanoTime() < joinDeadline) {
                    Thread.sleep(20);
                }
                assertFalse(worker.isAlive(), "timed out waiting for drained worker shutdown");

                TaskResultSnapshot snapshot = client.awaitTaskResult(queue, spawned.taskId(),
                        AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(10)));
                assertEquals(TaskResultState.COMPLETED, snapshot.state());
            } finally {
                release.countDown();
                worker.interrupt();
                worker.join(Duration.ofSeconds(5).toMillis());
            }
        }
    }

    // ---- helpers ------------------------------------------------------------

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Throwable;
    }

    private static AbsurdTimeoutException expectTimeout(ThrowingRunnable r) {
        try {
            r.run();
        } catch (AbsurdTimeoutException e) {
            return e;
        } catch (Throwable t) {
            throw new AssertionError("expected AbsurdTimeoutException but got " + t.getClass().getName() + ": " + t.getMessage(), t);
        }
        throw new AssertionError("expected AbsurdTimeoutException to be thrown");
    }
}
