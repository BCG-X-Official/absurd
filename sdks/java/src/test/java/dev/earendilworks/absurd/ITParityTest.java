package dev.earendilworks.absurd;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Port of {@code sdks/go/tests/parity_test.go}, method-for-method, to JUnit 5.
 * Each test below mirrors a {@code func Test...} in that file and exercises the
 * same Postgres-backed behaviour through the Java SDK.
 */
@Timeout(60)
class ITParityTest extends AbstractAbsurdIT {

    // mirrors TestListQueues
    @Test
    void listQueues() {
        String queueA = randomQueue("java_list_a");
        String queueB = randomQueue("java_list_b");
        try (Absurd client = newClient(queueA)) {
            client.createQueue(queueB);

            List<String> queues = client.listQueues();
            assertTrue(queues.contains(queueA), "expected " + queueA + " in " + queues);
            assertTrue(queues.contains(queueB), "expected " + queueB + " in " + queues);
        }
    }

    // mirrors TestQueuePolicyMethods
    @Test
    void queuePolicyMethods() {
        String queue = randomQueue("java_queue_policy");
        try (Absurd client = newClient(queue)) {
            // recreate with options (newClient already created it unpartitioned)
            client.dropQueue(queue);
            int limit = 77;
            client.createQueue(queue, CreateQueueOptions.builder()
                    .storageMode(QueueStorageMode.PARTITIONED)
                    .policy(p -> p
                            .partitionLookahead("35 days")
                            .partitionLookback("2 days")
                            .cleanupTtl("12345 seconds")
                            .cleanupLimit(limit)
                            .detachMode(QueueDetachMode.EMPTY)
                            .detachMinAge("45 days")));

            QueuePolicy policy = client.getQueuePolicy(queue);
            assertNotNull(policy);
            assertEquals(QueueStorageMode.PARTITIONED, policy.storageMode());
            assertEquals("35 days", policy.partitionLookahead());
            assertEquals("2 days", policy.partitionLookback());
            assertTrue("3:25:45".equals(policy.cleanupTtl()) || "03:25:45".equals(policy.cleanupTtl()),
                    "cleanupTtl=" + policy.cleanupTtl());
            assertEquals(77, policy.cleanupLimit());
            assertEquals(QueueDetachMode.EMPTY, policy.detachMode());
            assertEquals("45 days", policy.detachMinAge());

            int updatedLimit = 12;
            client.setQueuePolicy(queue, QueuePolicyOptions.builder()
                    .cleanupTtl("4321 seconds")
                    .cleanupLimit(updatedLimit));

            QueuePolicy updated = client.getQueuePolicy(queue);
            assertNotNull(updated);
            assertTrue("1:12:01".equals(updated.cleanupTtl()) || "01:12:01".equals(updated.cleanupTtl()),
                    "updated cleanupTtl=" + updated.cleanupTtl());
            assertEquals(updatedLimit, updated.cleanupLimit());
        }
    }

    // mirrors TestSpawnOptionsParity
    @Test
    void spawnOptionsParity() throws Exception {
        String queue = randomQueue("java_spawn_opts");
        try (Absurd client = newClient(queue)) {
            client.register(Absurd.task("opts",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> Map.of("ok", true)));

            SpawnResult spawned = client.spawn("opts", Map.of("value", 42), SpawnOptions.builder()
                    .maxAttempts(3)
                    .addHeader("trace_id", "abc")
                    .retryStrategy(RetryStrategy.fixed(30))
                    .cancellation(new CancellationPolicy().maxDelay(Duration.ofSeconds(60)).maxDuration(Duration.ofSeconds(120)))
                    .idempotencyKey("idem-1"));
            assertTrue(spawned.created());

            try (Connection c = openConnection()) {
                AbstractAbsurdIT.TaskRow row = fetchTaskRow(c, queue, spawned.taskId());
                assertEquals(1, row.attempts());
                assertEquals("abc", row.headers().get("trace_id").asText());
                assertEquals("fixed", row.retryStrategy().get("kind").asText());
                assertEquals(60, row.cancellation().get("max_delay").asInt());
                assertEquals(120, row.cancellation().get("max_duration").asInt());
            }

            SpawnResult dupe = client.spawn("opts", Map.of("value", 99),
                    SpawnOptions.builder().idempotencyKey("idem-1"));
            assertEquals(spawned.taskId(), dupe.taskId());
            assertEquals(spawned.runId(), dupe.runId());
            assertEquals(spawned.attempt(), dupe.attempt());
            assertFalse(dupe.created());

            try (Connection c = openConnection()) {
                assertEquals(1, countTasks(c, queue));
            }
        }
    }

    // mirrors TestDefaultCancellationApplied
    @Test
    void defaultCancellationApplied() throws Exception {
        String queue = randomQueue("java_default_cancel");
        try (SingleConnectionDataSource ds = singleConnectionDataSource();
             Absurd client = newClient(ds, queue);
             Connection c = ds.getConnection()) {
            Instant base = Instant.parse("2024-05-01T08:00:00Z");
            setFakeNow(c, base);

            client.register(Absurd.task("slow",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> Map.of("ok", true),
                    TaskOptions.builder().defaultCancellation(new CancellationPolicy().maxDelaySeconds(60))));

            SpawnResult spawned = client.spawn("slow", null);

            setFakeNow(c, base.plusSeconds(61));
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());

            TaskRow row = fetchTaskRow(c, queue, spawned.taskId());
            assertEquals(TaskResultState.CANCELLED.sqlValue(), row.state());
            assertNotNull(row.cancelledAt(), "expected cancelled_at to be set");

            setFakeNow(c, null);
        }
    }

    // mirrors TestRetryTaskParity
    @Test
    void retryTaskParity() throws Exception {
        String queue = randomQueue("java_retry_task");
        try (Absurd client = newClient(queue); Connection c = openConnection()) {
            client.register(Absurd.task("checkpoint-then-fail",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        ctx.step("step-1", new TypeReference<Map<String, Object>>() {},
                                () -> Map.of("ok", true));
                        throw new RuntimeException("boom");
                    },
                    TaskOptions.builder().defaultMaxAttempts(1)));

            SpawnResult spawned = client.spawn("checkpoint-then-fail", Map.of("payload", 1));
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());

            TaskRow row = fetchTaskRow(c, queue, spawned.taskId());
            assertEquals(TaskResultState.FAILED.sqlValue(), row.state());
            assertEquals(1, row.attempts());
            assertEquals(1, countCheckpoints(c, queue, spawned.taskId()));

            SpawnResult retry = client.retryTask(queue, spawned.taskId(), RetryTaskOptions.builder());
            assertEquals(spawned.taskId(), retry.taskId());
            assertEquals(2, retry.attempt());
            assertFalse(retry.created());

            SpawnResult spawned2 = client.spawn("checkpoint-then-fail", Map.of("payload", 2));
            client.workBatch(WorkBatchOptions.builder().workerId("worker").batchSize(10).build());

            SpawnResult respawn = client.retryTask(queue, spawned2.taskId(),
                    RetryTaskOptions.builder().spawnNew(true));
            assertTrue(respawn.created());
            assertEquals(1, respawn.attempt());
            assertFalse(respawn.taskId().equals(spawned2.taskId()));
            assertEquals(0, countCheckpoints(c, queue, respawn.taskId()));
        }
    }

    // mirrors TestUnknownTaskRequiresExplicitQueueAtSpawn
    @Test
    void unknownTaskRequiresExplicitQueueAtSpawn() {
        String queue = randomQueue("java_unknown");
        try (Absurd client = newClient(queue)) {
            AbsurdException err = assertThrows(() -> client.spawn("ghost-task", Map.of("value", 1)));
            assertTrue(err.getMessage().contains("task \"ghost-task\" is not registered"),
                    "unexpected error: " + err.getMessage());
        }
    }

    // mirrors TestUnknownTaskWithExplicitQueueDefersClaimedRun
    @Test
    void unknownTaskWithExplicitQueueDefersClaimedRun() throws Exception {
        String queue = randomQueue("java_unknown_explicit");
        try (SingleConnectionDataSource ds = singleConnectionDataSource();
             Absurd client = newClient(ds, queue);
             Connection c = ds.getConnection()) {
            Instant base = Instant.parse("2024-04-01T10:00:00Z");
            setFakeNow(c, base);

            SpawnResult spawned = client.spawn("ghost-task", Map.of("value", 1),
                    SpawnOptions.builder().queueName(queue).maxAttempts(1));
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());

            TaskRow row = fetchTaskRow(c, queue, spawned.taskId());
            assertEquals(TaskResultState.SLEEPING.sqlValue(), row.state());
            assertEquals(1, row.attempts());

            RunRow run = fetchRunRow(c, queue, spawned.runId());
            assertEquals("sleeping", run.state());
            assertNotNull(run.availableAt(), "expected available_at to be set");
            assertTrue(run.availableAt().isAfter(base),
                    "available_at should be after base: base=" + base + " available_at=" + run.availableAt());
            assertNull(run.failureReason(),
                    "expected no failure reason, got: " + run.failureReason());

            setFakeNow(c, null);
        }
    }

    // mirrors TestSleepForSchedulesRelativeToDatabaseClock
    @Test
    void sleepForSchedulesRelativeToDatabaseClock() throws Exception {
        String queue = randomQueue("java_sleep_db_clock");
        try (SingleConnectionDataSource ds = singleConnectionDataSource();
             Absurd client = newClient(ds, queue);
             Connection c = ds.getConnection()) {

            Instant dbNow = Instant.now().plusSeconds(60);
            setFakeNow(c, dbNow);

            int[] calls = {0};
            client.register(Absurd.task("sleep-for-db-clock",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        calls[0]++;
                        ctx.sleepFor("wait-for", Duration.ofSeconds(10));
                        return Map.of("resumed", true);
                    }));

            SpawnResult spawned = client.spawn("sleep-for-db-clock", null);
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());
            assertEquals(1, calls[0]);

            RunRow run = fetchRunRow(c, queue, spawned.runId());
            assertEquals("sleeping", run.state());
            Instant availableAt = run.availableAt();
            assertNotNull(availableAt);
            assertTrue(!availableAt.isBefore(dbNow.plusSeconds(9)) && !availableAt.isAfter(dbNow.plusSeconds(11)),
                    "available_at not scheduled relative to DB clock: dbNow=" + dbNow + " available_at=" + availableAt);

            // A second batch must NOT claim the sleeping task before the DB-relative wake time.
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());
            assertEquals(1, calls[0], "sleeping task was claimed again before wake time");

            JsonNode checkpointState = fetchCheckpointState(c, queue, spawned.taskId(), "wait-for");
            assertNotNull(checkpointState, "expected 'wait-for' checkpoint");
            Instant checkpointWake = Instant.parse(checkpointState.asText());
            assertTrue(checkpointWake.isBefore(dbNow),
                    "checkpoint should remain a process-clock timestamp before dbNow: dbNow=" + dbNow + " checkpoint=" + checkpointWake);

            setFakeNow(c, null);
        }
    }

    // mirrors TestQueueMismatchFailsClaimedRunImmediately
    @Test
    void queueMismatchFailsClaimedRunImmediately() throws Exception {
        String queue = randomQueue("java_queue_mismatch");
        String otherQueue = randomQueue("java_queue_mismatch_other");
        try (Absurd workerClient = newClient(queue);
             Absurd producer = Absurd.build(Options.builder().dataSource(sharedDataSource()).queueName(queue))) {
            workerClient.createQueue(otherQueue);
            workerClient.register(Absurd.task("misqueued-task",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> Map.of("ok", true),
                    TaskOptions.builder().queueName(otherQueue).defaultMaxAttempts(1)));

            SpawnResult spawned = producer.spawn("misqueued-task", null,
                    SpawnOptions.builder().queueName(queue).maxAttempts(1));
            workerClient.workBatch(WorkBatchOptions.builder().workerId("worker").build());

            try (Connection c = openConnection()) {
                TaskRow row = fetchTaskRow(c, queue, spawned.taskId());
                assertEquals(TaskResultState.FAILED.sqlValue(), row.state());
                assertEquals(1, row.attempts());
                JsonNode failure = fetchFailure(c, queue, spawned.runId());
                String message = failure.get("message").asText();
                assertTrue(message.contains("queue mismatch"), "unexpected failure: " + failure);
            }
        }
    }

    // mirrors TestCancelTaskParity
    @Test
    void cancelTaskParity() throws Exception {
        String queue = randomQueue("java_cancel");
        try (Absurd client = newClient(queue); Connection c = openConnection()) {
            client.register(Absurd.task("pending-cancel",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> Map.of("ok", true)));

            SpawnResult spawned = client.spawn("pending-cancel", Map.of("data", 1));
            client.cancelTask(queue, spawned.taskId());

            TaskRow row = fetchTaskRow(c, queue, spawned.taskId());
            assertEquals(TaskResultState.CANCELLED.sqlValue(), row.state());
            assertNotNull(row.cancelledAt(), "expected cancelled_at to be set");
        }
    }

    // mirrors TestHooksParity
    @Test
    void hooksParity() throws Exception {
        String queue = randomQueue("java_hooks");
        java.util.List<String> order = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        java.util.List<Map<String, Object>> capturedHeaders = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

        try (Absurd client = Absurd.build(Options.builder()
                .dataSource(sharedDataSource())
                .queueName(queue)
                .hooks(Hooks.builder()
                        .beforeSpawn((taskName, params, opts) -> {
                            Map<String, Object> headers = new HashMap<>();
                            headers.put("trace_id", "trace-123");
                            headers.put("correlation_id", "corr-456");
                            return opts.headers(headers);
                        })
                        .wrapTaskExecution((ctx, execute) -> {
                            order.add("before");
                            Object rv = execute.get();
                            order.add("after");
                            return rv;
                        })))) {
            client.createQueue(queue);
            client.register(Absurd.task("capture",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        order.add("handler");
                        capturedHeaders.add(ctx.headers());
                        return "done";
                    }));

            client.spawn("capture", null);
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());

            assertEquals(List.of("before", "handler", "after"), order, "unexpected order: " + order);
            assertEquals(1, capturedHeaders.size());
            assertEquals("trace-123", capturedHeaders.get(0).get("trace_id"));
            assertEquals("corr-456", capturedHeaders.get(0).get("correlation_id"));
        }
    }

    // mirrors TestTaskContextAwaitTaskResultParity
    @Test
    void taskContextAwaitTaskResultParity() throws Exception {
        String parentQueue = randomQueue("java_parent");
        String childQueue = randomQueue("java_child");
        try (Absurd parentClient = newClient(parentQueue);
             Absurd childClient = newClient(childQueue)) {

            childClient.register(Absurd.task("child",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> Map.of("child", "ok")));
            parentClient.register(Absurd.task("parent",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        TaskResultSnapshot snapshot = ctx.awaitTaskResult(childQueue,
                                (String) params.get("child_id"),
                                AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(5)));
                        return Json.convert(parentClient.objectMapper(), snapshot.result(),
                                new TypeReference<Map<String, Object>>() {});
                    }));

            SpawnResult childSpawned = childClient.spawn("child", null);
            SpawnResult parentSpawned = parentClient.spawn("parent",
                    Map.of("child_id", childSpawned.taskId()));

            Thread childWorker = new Thread(() -> {
                try {
                    Thread.sleep(150);
                    childClient.workBatch(WorkBatchOptions.builder().workerId("child-worker").build());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            childWorker.start();

            parentClient.workBatch(WorkBatchOptions.builder()
                    .workerId("parent-worker").claimTimeout(Duration.ofSeconds(1)).build());
            childWorker.join();

            TaskResultSnapshot snapshot = parentClient.awaitTaskResult(parentQueue, parentSpawned.taskId(),
                    AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(12)));
            assertEquals(TaskResultState.COMPLETED, snapshot.state());
            assertEquals("ok", snapshot.result().get("child").asText());
        }
    }

    // mirrors TestTaskContextAwaitTaskResultCheckpointSurvivesChildCleanupOnRetry
    @Test
    void taskContextAwaitTaskResultCheckpointSurvivesChildCleanupOnRetry() throws Exception {
        String parentQueue = randomQueue("java_parent_cleanup");
        String childQueue = randomQueue("java_child_cleanup");
        try (Absurd parentClient = newClient(parentQueue);
             Absurd childClient = newClient(childQueue);
             Connection c = openConnection()) {

            childClient.register(Absurd.task("child",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> Map.of("child", "ok")));
            parentClient.register(Absurd.task("parent",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        TaskResultSnapshot snapshot = ctx.awaitTaskResult(childQueue,
                                (String) params.get("child_id"),
                                AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(5)));
                        Map<String, Object> result = Json.convert(parentClient.objectMapper(), snapshot.result(),
                                new TypeReference<Map<String, Object>>() {});
                        if (ctx.attempt() == 1) {
                            throw new RuntimeException("retry after child result observed");
                        }
                        return result;
                    },
                    TaskOptions.builder().defaultMaxAttempts(2)));

            SpawnResult childSpawned = childClient.spawn("child", null);
            childClient.workBatch(WorkBatchOptions.builder().workerId("child-worker").build());

            SpawnResult parentSpawned = parentClient.spawn("parent",
                    Map.of("child_id", childSpawned.taskId()));
            parentClient.workBatch(WorkBatchOptions.builder().workerId("parent-worker").build());
            assertEquals(1, countCheckpoints(c, parentQueue, parentSpawned.taskId()),
                    "expected durable child-result checkpoint");

            int deleted = cleanupTasks(c, childQueue, 0, 10);
            assertEquals(1, deleted, "expected 1 deleted child task");
            assertNull(childClient.fetchTaskResult(childQueue, childSpawned.taskId()),
                    "expected cleaned-up child snapshot to be gone");

            parentClient.workBatch(WorkBatchOptions.builder().workerId("parent-worker").build());
            TaskResultSnapshot snapshot = parentClient.awaitTaskResult(parentQueue, parentSpawned.taskId(),
                    AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(5)));
            assertEquals(TaskResultState.COMPLETED, snapshot.state());
            assertEquals("ok", snapshot.result().get("child").asText());
        }
    }

    // mirrors TestTaskContextAwaitTaskResultHeartbeatUsesReceiverState
    @Test
    void taskContextAwaitTaskResultHeartbeatUsesReceiverState() throws Exception {
        String parentQueue = randomQueue("java_parent_heartbeat");
        String childQueue = randomQueue("java_child_heartbeat");
        try (Absurd parentClient = newClient(parentQueue);
             Absurd childClient = newClient(childQueue)) {

            childClient.register(Absurd.task("slow-child",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        Thread.sleep(3_000);
                        return Map.of("child", "ok");
                    }));
            parentClient.register(Absurd.task("parent",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        TaskResultSnapshot snapshot = ctx.awaitTaskResult(childQueue,
                                (String) params.get("child_id"),
                                AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(10)));
                        return Json.convert(parentClient.objectMapper(), snapshot.result(),
                                new TypeReference<Map<String, Object>>() {});
                    }));

            SpawnResult childSpawned = childClient.spawn("slow-child", null);
            SpawnResult parentSpawned = parentClient.spawn("parent",
                    Map.of("child_id", childSpawned.taskId()));

            Thread childWorker = new Thread(() ->
                    childClient.workBatch(WorkBatchOptions.builder().workerId("child-worker").build()));
            childWorker.start();

            parentClient.workBatch(WorkBatchOptions.builder()
                    .workerId("parent-worker").claimTimeout(Duration.ofSeconds(1)).build());
            childWorker.join();

            TaskResultSnapshot snapshot = parentClient.awaitTaskResult(parentQueue, parentSpawned.taskId(),
                    AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(5)));
            assertEquals(TaskResultState.COMPLETED, snapshot.state());
            assertEquals("ok", snapshot.result().get("child").asText());
        }
    }

    // mirrors TestFailureIncludesTraceback
    @Test
    void failureIncludesTraceback() throws Exception {
        String queue = randomQueue("java_traceback");
        try (Absurd client = newClient(queue); Connection c = openConnection()) {
            client.register(Absurd.task("boom",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> { throw new RuntimeException("boom"); },
                    TaskOptions.builder().defaultMaxAttempts(1)));

            SpawnResult spawned = client.spawn("boom", null);
            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());

            JsonNode failure = fetchFailure(c, queue, spawned.runId());
            assertEquals("boom", failure.get("message").asText());
            assertFalse(failure.get("traceback").asText().isEmpty(), "expected traceback: " + failure);
            assertTrue(failure.has("name") && failure.get("name").isTextual(), "expected failure name: " + failure);
        }
    }

    // mirrors TestInvalidHeadersFailRun
    @Test
    void invalidHeadersFailRun() throws Exception {
        String queue = randomQueue("java_invalid_headers");
        try (Absurd client = newClient(queue); Connection c = openConnection()) {
            client.register(Absurd.task("headered",
                    new TypeReference<Map<String, Object>>() {},
                    (ctx, params) -> {
                        ctx.headers();
                        return Map.of("ok", true);
                    }));

            SpawnResult spawned = client.spawn("headered", null);

            try (PreparedStatement ps = c.prepareStatement(
                    "update absurd.t_" + queue + " set headers = '\"not-an-object\"'::jsonb where task_id = ?")) {
                ps.setObject(1, java.util.UUID.fromString(spawned.taskId()));
                ps.execute();
            }

            client.workBatch(WorkBatchOptions.builder().workerId("worker").build());

            JsonNode failure = fetchFailure(c, queue, spawned.runId());
            String message = failure.get("message").asText();
            assertTrue(message.contains("invalid task headers"), "unexpected failure: " + failure);
        }
    }

    // ---- small assertion helper ----

    private static AbsurdException assertThrows(Runnable r) {
        try {
            r.run();
        } catch (AbsurdException e) {
            return e;
        } catch (Throwable t) {
            throw new AssertionError("expected AbsurdException but got " + t.getClass().getName() + ": " + t.getMessage(), t);
        }
        throw new AssertionError("expected AbsurdException to be thrown");
    }
}
