package dev.earendilworks.absurd.examples;

import com.fasterxml.jackson.core.type.TypeReference;
import dev.earendilworks.absurd.Absurd;
import dev.earendilworks.absurd.AwaitEventOptions;
import dev.earendilworks.absurd.AwaitTaskResultOptions;
import dev.earendilworks.absurd.TaskContext;
import dev.earendilworks.absurd.TaskOptions;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Worker example for the Absurd Java SDK quickstart.  Mirrors the Go SDK's
 * {@code provision-user} example.
 *
 * <p>Run after initializing the schema and creating the {@code default} queue:
 * <pre>
 *   uvx absurdctl init -d absurd
 *   uvx absurdctl create-queue -d absurd default
 * </pre>
 */
public class Worker {

    public record ProvisionUserParams(String userId, String email) {}
    public record UserRecord(String userId, String email, Instant createdAt) {}
    public record OutageState(boolean simulated) {}
    public record DeliveryResult(boolean sent, String provider, String to) {}
    public record ActivationEvent(Instant activatedAt) {}
    public record ProvisionUserResult(String userId, String email, DeliveryResult delivery,
                                      String status, Instant activatedAt) {}

    public static void main(String[] args) {
        Absurd app = Absurd.build(o -> o
                .queueName("default")
                .databaseUrl("jdbc:postgresql://localhost/absurd"));

        app.register(Absurd.task("provision-user",
                new TypeReference<ProvisionUserParams>() {},
                (TaskContext ctx, ProvisionUserParams params) -> {
                    UserRecord user = ctx.step("create-user-record",
                            new TypeReference<UserRecord>() {},
                            () -> new UserRecord(params.userId(), params.email(), Instant.now()));

                    // Demo: fail once after the first checkpoint so retry is visible.
                    var outage = ctx.<OutageState>beginStep("demo-transient-outage",
                            new TypeReference<OutageState>() {});
                    if (!outage.done()) {
                        System.err.println("[" + ctx.taskID() + "] simulating a temporary email provider outage");
                        outage.complete(new OutageState(true));
                        throw new RuntimeException("temporary email provider outage");
                    }

                    DeliveryResult delivery = ctx.step("send-activation-email",
                            new TypeReference<DeliveryResult>() {},
                            () -> new DeliveryResult(true, "demo-mail", user.email()));

                    String eventName = "user-activated:" + user.userId();
                    System.err.println("[" + ctx.taskID() + "] waiting for " + eventName);
                    ActivationEvent activation = ctx.awaitEvent(eventName,
                            new TypeReference<ActivationEvent>() {},
                            AwaitEventOptions.builder().timeout(Duration.ofHours(1)));

                    return new ProvisionUserResult(user.userId(), user.email(),
                            delivery, "active", activation.activatedAt());
                },
                TaskOptions.builder().defaultMaxAttempts(5)));

        System.err.println("worker listening on queue default");
        app.runWorker(o -> o.concurrency(4));
    }
}
