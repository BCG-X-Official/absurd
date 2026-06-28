package dev.earendilworks.absurd;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Internal DTO for a row returned by {@code absurd.claim_task}.
 */
public final class ClaimedTask {
    public final String runId;
    public final String taskId;
    public final int attempt;
    public final String taskName;
    public final JsonNode params;
    public final JsonNode headers;
    public final String wakeEvent;
    public final JsonNode eventPayload;

    public ClaimedTask(String runId, String taskId, int attempt, String taskName,
                       JsonNode params, JsonNode headers, String wakeEvent, JsonNode eventPayload) {
        this.runId = runId;
        this.taskId = taskId;
        this.attempt = attempt;
        this.taskName = taskName;
        this.params = params;
        this.headers = headers;
        this.wakeEvent = wakeEvent;
        this.eventPayload = eventPayload;
    }
}
