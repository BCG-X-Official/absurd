package dev.earendilworks.absurd;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.NullNode;
import dev.earendilworks.absurd.Json;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonTest {

    private final ObjectMapper mapper = Json.defaultMapper();

    @Test
    void toJsonNullRendersNull() {
        assertEquals("null", Json.toJson(mapper, null));
    }

    @Test
    void parseEmptyReturnsNullNode() {
        assertTrue(Json.parse(mapper, null) instanceof NullNode);
        assertTrue(Json.parse(mapper, "") instanceof NullNode);
    }

    @Test
    void buildObjectSkipsNulls() {
        Map<String, Object> entries = new LinkedHashMap<>();
        entries.put("a", 1);
        entries.put("b", null);
        entries.put("c", "x");
        assertEquals("{\"a\":1,\"c\":\"x\"}", Json.buildObject(mapper, entries));
    }

    @Test
    void convertIntNodeToInt() {
        assertEquals(42, Json.convert(mapper, IntNode.valueOf(42), Integer.class));
    }
}
