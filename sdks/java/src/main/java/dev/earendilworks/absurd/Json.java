package dev.earendilworks.absurd;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import dev.earendilworks.absurd.AbsurdException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Internal JSON helpers.  All serialization goes through a single shared
 * {@link ObjectMapper} so behavior is consistent across the SDK.
 */
public final class Json {

    private Json() {}

    public static ObjectMapper defaultMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.setNodeFactory(JsonNodeFactory.withExactBigDecimals(false));
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        mapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        return mapper;
    }

    public static String toJson(ObjectMapper mapper, Object value) {
        try {
            return mapper.writeValueAsString(value == null ? NullNode.getInstance() : value);
        } catch (Exception e) {
            throw new AbsurdException("failed to serialize JSON: " + e.getMessage(), e);
        }
    }

    public static JsonNode parse(ObjectMapper mapper, String json) {
        if (json == null || json.isEmpty()) {
            return NullNode.getInstance();
        }
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new AbsurdException("failed to parse JSON: " + e.getMessage(), e);
        }
    }

    public static <T> T convert(ObjectMapper mapper, JsonNode node, JavaType type) {
        try {
            return mapper.treeToValue(node == null ? NullNode.getInstance() : node, mapper.constructType(type));
        } catch (Exception e) {
            throw new AbsurdException("failed to deserialize JSON into " + type + ": " + e.getMessage(), e);
        }
    }

    public static <T> T convert(ObjectMapper mapper, JsonNode node, TypeReference<T> type) {
        try {
            return mapper.treeToValue(node == null ? NullNode.getInstance() : node,
                    mapper.getTypeFactory().constructType(type));
        } catch (Exception e) {
            throw new AbsurdException("failed to deserialize JSON: " + e.getMessage(), e);
        }
    }

    public static <T> T convert(ObjectMapper mapper, JsonNode node, Class<T> type) {
        try {
            return mapper.treeToValue(node == null ? NullNode.getInstance() : node, type);
        } catch (Exception e) {
            throw new AbsurdException("failed to deserialize JSON into " + type + ": " + e.getMessage(), e);
        }
    }

    /** Builds a JSON object string from the supplied entries, skipping null values. */
    public static String buildObject(ObjectMapper mapper, Map<String, ?> entries) {
        Map<String, Object> filtered = new LinkedHashMap<>();
        if (entries != null) {
            for (Map.Entry<String, ?> e : entries.entrySet()) {
                if (e.getValue() != null) {
                    filtered.put(e.getKey(), e.getValue());
                }
            }
        }
        return toJson(mapper, filtered);
    }
}
