package dev.earendilworks.absurd;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.Objects;

/**
 * Options for constructing an {@link Absurd} client via
 * {@link Absurd#builder()}.
 */
public final class Options {
    private static final Logger LOG = LoggerFactory.getLogger(Options.class);

    private DataSource dataSource;
    private String databaseUrl;
    private String queueName = "default";
    private int defaultMaxAttempts = 5;
    private ObjectMapper objectMapper;
    private Hooks hooks;

    /** An explicit, owned-or-shared {@link DataSource}.  If omitted a Postgres one is built from {@link #databaseUrl}. */
    public Options dataSource(DataSource v) { this.dataSource = v; return this; }
    public DataSource dataSource() { return dataSource; }

    /** JDBC URL, e.g. {@code jdbc:postgresql://localhost/absurd}.  Falls back to env vars. */
    public Options databaseUrl(String v) { this.databaseUrl = v; return this; }
    public String databaseUrl() { return databaseUrl; }

    /** Default queue name for this client. */
    public Options queueName(String v) { this.queueName = Objects.requireNonNull(v); return this; }
    public String queueName() { return queueName; }

    public Options defaultMaxAttempts(int v) { this.defaultMaxAttempts = v; return this; }
    public int defaultMaxAttempts() { return defaultMaxAttempts; }

    /** Custom Jackson mapper; a fresh default one is used otherwise. */
    public Options objectMapper(ObjectMapper v) { this.objectMapper = v; return this; }
    public ObjectMapper objectMapper() { return objectMapper; }

    public Options hooks(Hooks v) { this.hooks = v; return this; }
    public Hooks hooks() { return hooks; }

    /** Returns a fresh mutable {@link Options}. */
    public static Options builder() {
        return new Options();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public Options build() { return this; }
}
