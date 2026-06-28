# Quickstart (Java)

A `provision-user` workflow with checkpoints, a simulated transient failure
(visible retry), and a durable `awaitEvent` suspension.

## 1. Set up the database

```bash
uvx absurdctl init -d absurd
uvx absurdctl create-queue -d absurd default
```

## 2. Run the worker

```bash
cd sdks/java
mvn -q compile
CP=$(mvn -q dependency:build-classpath -Dmdep.outputFile=/tmp/cp.txt; cat /tmp/cp.txt)
javac -cp "target/classes:$CP" -d target/examples examples/quickstart/*.java
java -cp "target/examples:target/classes:$CP" dev.earendilworks.absurd.examples.Worker
```

## 3. Spawn a task from another shell

```bash
java -cp "target/examples:target/classes:$CP" dev.earendilworks.absurd.examples.Client alice --await
```

Then emit the activation event the task is waiting for:

```bash
uvx absurdctl emit-event -d absurd default user-activated:alice '{"activated_at":"2026-01-01T00:00:00Z"}'
```

The client will print the final `completed` snapshot once the event is
delivered and the worker resumes the run.
