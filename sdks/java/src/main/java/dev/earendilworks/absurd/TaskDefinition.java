package dev.earendilworks.absurd;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JavaType;

import java.lang.reflect.Type;

/**
 * A registered task definition: a name, the parameter type to deserialize, and
 * the handler.
 *
 * <p>Create one with {@link Absurd#task(String, Class, TaskHandler)} or
 * {@link Absurd#task(String, TypeReference, TaskHandler)}, then pass it to
 * {@link Absurd#register(TaskDefinition)}.
 */
public final class TaskDefinition<P, R> {
    private final String name;
    private final Type paramsType;
    private final TaskHandler<P, R> handler;
    private final TaskOptions options;

    TaskDefinition(String name, Type paramsType, TaskHandler<P, R> handler, TaskOptions options) {
        if (name == null || name.isBlank()) {
            throw new AbsurdException("task registration requires a name");
        }
        this.name = name;
        this.paramsType = paramsType;
        this.handler = handler;
        this.options = options == null ? TaskOptions.builder() : options;
    }

    public String name() { return name; }
    public Type paramsType() { return paramsType; }
    public TaskHandler<P, R> handler() { return handler; }
    public TaskOptions options() { return options; }

    JavaType resolveParamsType(Absurd client) {
        return client.objectMapper().getTypeFactory().constructType(paramsType);
    }
}
