package dev.earendilworks.absurd;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResolveUrlTest {

    @Test
    void defaultsToLocalAbsurd() {
        assertEquals("jdbc:postgresql://localhost/absurd", Absurd.resolveJdbcUrl(null));
    }

    @Test
    void rewritesPostgresqlScheme() {
        assertEquals("jdbc:postgresql://localhost/mydb",
                Absurd.resolveJdbcUrl("postgresql://localhost/mydb"));
    }

    @Test
    void rewritesPostgresScheme() {
        assertEquals("jdbc:postgresql://localhost/mydb",
                Absurd.resolveJdbcUrl("postgres://localhost/mydb"));
    }

    @Test
    void acceptsJdbcUrlAsIs() {
        assertEquals("jdbc:postgresql://host:5433/db",
                Absurd.resolveJdbcUrl("jdbc:postgresql://host:5433/db"));
    }

    @Test
    void acceptsBareDsnDbname() {
        assertEquals("jdbc:postgresql://localhost/widgets",
                Absurd.resolveJdbcUrl("dbname=widgets user=alice"));
    }
}
