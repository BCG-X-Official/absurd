package dev.earendilworks.absurd.examples;

import dev.earendilworks.absurd.Absurd;
import dev.earendilworks.absurd.AwaitTaskResultOptions;
import dev.earendilworks.absurd.SpawnOptions;
import dev.earendilworks.absurd.SpawnResult;
import dev.earendilworks.absurd.TaskResultSnapshot;
import dev.earendilworks.absurd.examples.Worker.ProvisionUserParams;

import java.time.Duration;
import java.util.ArrayDeque;

/**
 * Client example for the Absurd Java SDK quickstart.  Spawns the
 * {@code provision-user} task and optionally waits for completion.
 *
 * <p>Usage:
 * <pre>
 *   java ...Client [userId] [email] [--await]
 * </pre>
 */
public class Client {

    public static void main(String[] args) {
        boolean await = false;
        String userId = "alice";
        String email = null;
        ArrayDeque<String> positionals = new ArrayDeque<>();
        for (String a : args) {
            if ("--await".equals(a)) {
                await = true;
            } else if (!a.startsWith("--")) {
                positionals.add(a);
            }
        }
        if (!positionals.isEmpty()) {
            userId = positionals.pollFirst();
        }
        if (!positionals.isEmpty()) {
            email = positionals.pollFirst();
        }
        if (email == null) {
            email = userId + "@example.com";
        }

        try (Absurd app = Absurd.build(o -> o
                .queueName("default")
                .databaseUrl("jdbc:postgresql://localhost/absurd"))) {

            String queue = app.queueName();
            SpawnResult spawned = app.spawn("provision-user",
                    new ProvisionUserParams(userId, email),
                    SpawnOptions.builder().queueName(queue));
            System.out.println("spawned: " + spawned);

            TaskResultSnapshot snapshot = app.fetchTaskResult(queue, spawned.taskId());
            System.out.println("current snapshot: " + snapshot);

            if (await) {
                System.out.println("waiting for completion; emit user-activated:" + userId + " on queue default");
                TaskResultSnapshot done = app.awaitTaskResult(queue, spawned.taskId(),
                        AwaitTaskResultOptions.builder().timeout(Duration.ofMinutes(5)));
                System.out.println("final snapshot: " + done);
            }
        }
    }
}
