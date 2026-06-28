# Absurd SDK for Java

Java SDK for [Absurd](https://github.com/earendil-works/absurd): a
PostgreSQL-based durable task execution system.

Absurd is the simplest durable execution workflow system you can think of. It's
entirely based on Postgres and nothing else. It's almost as easy to use as a
queue, but it handles scheduling and retries, and it does all of that without
needing any other services besides Postgres.

**Disclaimer:** _this SDK is new and experimental_

## What is Durable Execution?

Durable execution (or durable workflows) is a way to run long-lived, reliable
functions that can survive crashes, restarts, and network failures without
losing state or duplicating work. Instead of running your logic in memory, a
durable execution system decomposes a task into smaller pieces (steps) and
records every step and decision.

## Installation

Add the dependency to your `pom.xml`:

```xml
<dependency>
  <groupId>dev.earendilworks</groupId>
  <artifactId>absurd-sdk</artifactId>
  <version>0.1.0</version>
</dependency>
```

or Gradle:

```groovy
implementation "dev.earendilworks:absurd-sdk:0.1.0"
```

The SDK pulls in the PostgreSQL JDBC driver and Jackson automatically.

## Prerequisites

Initialize Absurd in your PostgreSQL database before using the SDK:

```bash
# One-off usage
uvx absurdctl init -d your-database-name
uvx absurdctl create-queue -d your-database-name default

# Or install it once
uv tool install absurdctl
absurdctl init -d your-database-name
absurdctl create-queue -d your-database-name default
```

See the [absurdctl docs](https://earendil-works.github.io/absurd/tools/absurdctl/) for installation
details and the full CLI reference, including
[`uvx`](https://docs.astral.sh/uv/guides/tools/) usage.

## Quick Start

If you omit `databaseUrl`, the client uses the `ABSURD_DATABASE_URL`
environment variable, then `PGDATABASE`, then
`jdbc:postgresql://localhost/absurd`.

```java
import com.fasterxml.jackson.core.type.TypeReference;
import dev.earendilworks.absurd.*;
import java.util.Map;

public class Worker {
    public static void main(String[] args) {
        Absurd app = Absurd.build(o -> o
                .queueName("default")
                .databaseUrl("jdbc:postgresql://localhost/absurd"));

        app.register(Absurd.task("double",
                new TypeReference<Map<String, Integer>>() {},
                (ctx, params) -> {
                    int value = ctx.step("x2",
                            new TypeReference<Integer>() {},
                            () -> params.get("value") * 2);
                    return Map.of("value", value);
                }));

        app.runWorker(WorkerOptions.builder().concurrency(4));
    }
}
```

Spawning from anywhere:

```java
try (Absurd app = Absurd.build(o -> o.queueName("default"))) {
    SpawnResult spawned = app.spawn("double", Map.of("value", 21));
    System.out.println("task=" + spawned.taskId());

    TaskResultSnapshot done = app.awaitTaskResult(spawned.taskId(),
            AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(30)));
    System.out.println(done.result().get("value").asInt()); // 42
}
```

See [`examples/quickstart`](examples/quickstart) for a complete
provision-user example with checkpoints, transient-failure retry, and event
suspension.

## Spawning Tasks

```java
SpawnResult spawned = app.spawn("order-fulfillment",
        new OrderParams("42", 9999, List.of("widget-1"), "customer@example.com"),
        SpawnOptions.builder()
                .queueName(app.queueName())
                .maxAttempts(5)
                .idempotencyKey("order:42"));
```

For unregistered tasks, pass `SpawnOptions.queueName(...)` explicitly; per-task
defaults from registration are not available in that case.

## Task Result Snapshots

```java
TaskResultSnapshot snapshot = app.fetchTaskResult(queue, taskId);

TaskResultSnapshot final_ = app.awaitTaskResult(queue, taskId,
        AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(30)));
```

Inside a task you can durably wait for child tasks running in a _different_
queue:

```java
SpawnResult child = app.spawn("child-task", Map.of(),
        SpawnOptions.builder().queueName("child-workers"));
TaskResultSnapshot childResult = ctx.awaitTaskResult(
        "child-workers", child.taskId(),
        AwaitTaskResultOptions.builder().timeout(Duration.ofSeconds(30)));
```

## Emitting Events

```java
app.emitEvent("default", "shipment.packed:42",
        Map.of("tracking_number", "TRACK123"));
```

From inside a task, use the context's own queue:

```java
ctx.emitEvent("shipment.packed:42", Map.of("tracking_number", "TRACK123"));
```

## Idempotency Keys

Use the task ID to derive idempotency keys for external APIs:

```java
ctx.step("process-payment", new TypeReference<Payment>() {}, () -> {
    String idempotencyKey = ctx.taskID() + ":payment";
    return charge(idempotencyKey, params.amount());
});
```

## Decomposed Steps

If you need explicit before/after control, split `step` into `beginStep` +
`complete`:

```java
StepHandle<java.util.List<Map<String, Object>>> handle =
        ctx.<java.util.List<Map<String, Object>>>beginStep(
                "agent-turn", new TypeReference<>() {});

java.util.List<Map<String, Object>> messages;
if (handle.done()) {
    messages = handle.state();
} else {
    messages = List.of(Map.of("role", "assistant", "content", "hello"));
    handle.complete(messages);
}
```

This is useful when integrating with event-driven loops (for example agent
runtimes) where the checkpoint boundary is not a single inline callback.

## Queue Management

```java
app.createQueue("default");
app.createQueue("events", CreateQueueOptions.builder()
        .storageMode(QueueStorageMode.PARTITIONED)
        .policy(p -> p.cleanupTtl("7 days").detachMode(QueueDetachMode.EMPTY)));

QueuePolicy policy = app.getQueuePolicy("default");
app.dropQueue("old-queue");
```

## Building & Testing

```bash
cd sdks/java
mvn compile                # compile the SDK
mvn test                   # run unit tests (no Docker required)
mvn verify                 # also run integration tests (needs Docker)
```

Integration tests use [Testcontainers](https://java.testcontainers.org/) to
spin up Postgres 16 and apply `sql/absurd.sql` from the repository root. They
are a method-for-method port of the Go SDK parity suite
(`sdks/go/tests/parity_test.go` and `sdks/go/tests/absurd_test.go`), covering:
spawn options, retry/cancellation, queue policy, unknown-task deferral,
`sleepFor` DB-clock scheduling, queue-mismatch handling, hooks,
`TaskContext.awaitTaskResult` (incl. checkpoint survival across child cleanup
and heartbeat-driven lease extension), failure-traceback capture, invalid
headers, worker concurrency/shutdown drain, and negative-timeout fast-fails.

For local iteration without Testcontainers, point the suite at an external
Postgres (e.g. `docker run -p 55432:5432 ... postgres:16-alpine` with
`sql/absurd.sql` applied):

```bash
export ABSURD_TEST_JDBC_URL=jdbc:postgresql://localhost:55432/absurd
export ABSURD_TEST_JDBC_USER=absurd ABSURD_TEST_JDBC_PASSWORD=absurd
mvn verify
```

On macOS Docker Desktop / colima, the suite auto-discovers the Docker socket
and retries briefly while the container's host port forward comes up.

## License and Links

- [Examples](https://github.com/earendil-works/absurd/tree/main/sdks/java/examples)
- [Issue Tracker](https://github.com/earendil-works/absurd/issues)
- License: [Apache-2.0](https://github.com/earendil-works/absurd/blob/main/LICENSE)
