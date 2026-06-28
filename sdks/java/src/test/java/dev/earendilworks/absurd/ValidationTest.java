package dev.earendilworks.absurd;

import dev.earendilworks.absurd.Validation;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ValidationTest {

    @Test
    void rejectsEmptyQueueName() {
        assertThrows(AbsurdException.class, () -> Validation.validateQueueName(""));
        assertThrows(AbsurdException.class, () -> Validation.validateQueueName(null));
    }

    @Test
    void rejectsTooLongQueueName() {
        String tooLong = "q".repeat(Validation.MAX_QUEUE_NAME_LENGTH + 1);
        assertThrows(AbsurdException.class, () -> Validation.validateQueueName(tooLong));
    }

    @Test
    void acceptsValidQueueName() {
        assertEquals("default", Validation.validateQueueName("default"));
    }

    @Test
    void durationSecondsCeils() {
        assertEquals(1, Validation.durationSeconds(Duration.ofMillis(1)));
        assertEquals(1, Validation.durationSeconds(Duration.ofMillis(1000)));
        assertEquals(2, Validation.durationSeconds(Duration.ofMillis(1001)));
        assertEquals(0, Validation.durationSeconds(Duration.ZERO));
        assertEquals(0, Validation.durationSeconds(Duration.ofSeconds(-5)));
    }

    @Test
    void orString() {
        assertEquals("fallback", Validation.orString("", "fallback"));
        assertEquals("x", Validation.orString("x", "fallback"));
    }
}
