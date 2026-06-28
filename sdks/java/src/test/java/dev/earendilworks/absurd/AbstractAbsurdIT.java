package dev.earendilworks.absurd;

import org.junit.jupiter.api.BeforeAll;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Shared base for the absurd Java SDK integration tests.
 *
 * <p>Provisions a single Postgres 16 instance (via Testcontainers, or an
 * external database when {@code ABSURD_TEST_JDBC_URL} is set) and applies
 * {@code sql/absurd.sql} once.  Mirrors the shared-container pattern used by
 * the Go tests ({@code sdks/go/tests/absurd_test.go}) and the Python
 * {@code conftest.py}.
 *
 * <p>Also exposes raw-SQL inspection helpers ({@link #fetchTaskRow},
 * {@link #fetchFailure}, {@link #countTasks}, {@link #countCheckpoints}) and a
 * {@link #singleConnectionDataSource()} used by the {@code fake_now}-based
 * parity tests, mirroring Go's {@code setFakeNow} / {@code fetchTaskRow} etc.
 */
public abstract class AbstractAbsurdIT {

    /** Set to point the suite at an external Postgres instead of Testcontainers. */
    static final String ENV_JDBC_URL = System.getenv("ABSURD_TEST_JDBC_URL");
    static final String ENV_JDBC_USER = System.getenv().getOrDefault("ABSURD_TEST_JDBC_USER", "absurd");
    static final String ENV_JDBC_PASSWORD = System.getenv().getOrDefault("ABSURD_TEST_JDBC_PASSWORD", "absurd");

    private static final PostgreSQLContainer<?> PG;
    private static final DataSource SHARED_DS;
    private static final String JDBC_URL;
    private static final String JDBC_USER;
    private static final String JDBC_PASSWORD;

    static {
        // Mirror the Go tests: help Testcontainers find the Docker socket on macOS.
        if (System.getenv("DOCKER_HOST") == null) {
            Path dockerSock = Path.of(System.getProperty("user.home"), ".docker", "run", "docker.sock");
            if (Files.exists(dockerSock)) {
                System.setProperty("docker.host", "unix://" + dockerSock);
            }
        }

        if (ENV_JDBC_URL != null && !ENV_JDBC_URL.isEmpty()) {
            PG = null;
            JDBC_URL = ENV_JDBC_URL;
            JDBC_USER = ENV_JDBC_USER;
            JDBC_PASSWORD = ENV_JDBC_PASSWORD;
        } else {
            PG = new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("absurd")
                    .withUsername("absurd")
                    .withPassword("absurd");
            PG.start();
            JDBC_URL = PG.getJdbcUrl();
            JDBC_USER = PG.getUsername();
            JDBC_PASSWORD = PG.getPassword();
        }

        SHARED_DS = newDataSource(JDBC_URL, JDBC_USER, JDBC_PASSWORD);
        try {
            applySchema();
        } catch (IOException e) {
            throw new RuntimeException("failed to apply absurd.sql schema", e);
        }
    }

    private static void applySchema() throws IOException {
        Path schema = locateSchema();
        String sql = Files.readString(schema);
        // The container may report "started" a moment before its host port
        // forward is reachable (notably on colima); retry the connection.
        boolean applied = false;
        RuntimeException last = null;
        for (int attempt = 0; attempt < 20 && !applied; attempt++) {
            try (Connection c = SHARED_DS.getConnection()) {
                try (java.sql.Statement drop = c.createStatement()) {
                    drop.execute("DROP SCHEMA IF EXISTS absurd CASCADE");
                }
                try (java.sql.Statement st = c.createStatement()) {
                    st.execute(sql);
                }
                applied = true;
            } catch (SQLException e) {
                last = new RuntimeException("failed to apply schema " + schema, e);
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw last;
                }
            }
        }
        if (!applied && last != null) {
            throw last;
        }
    }

    private static Path locateSchema() {
        Path here = Path.of("").toAbsolutePath();
        for (Path p = here; p != null; p = p.getParent()) {
            Path candidate = p.resolve("sql").resolve("absurd.sql");
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("could not locate sql/absurd.sql from " + here);
    }

    private static PGSimpleDataSource newDataSource(String url, String user, String pw) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(url);
        ds.setUser(user);
        ds.setPassword(pw);
        return ds;
    }

    @BeforeAll
    static void ensureSchema() {
        // The static initializer applies the schema once; this anchor keeps
        // @BeforeAll semantics and fails fast if the container never started.
        assertNotNull(SHARED_DS, "shared DataSource not initialized");
    }

    // ---- client / queue helpers --------------------------------------------

    protected static String randomQueue(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    protected Absurd newClient(String queueName) {
        return newClient(SHARED_DS, queueName);
    }

    protected Absurd newClient(DataSource ds, String queueName) {
        Absurd app = Absurd.build(Options.builder()
                .dataSource(ds)
                .queueName(queueName));
        app.createQueue(queueName);
        return app;
    }

    protected Connection openConnection() throws SQLException {
        return SHARED_DS.getConnection();
    }

    protected DataSource sharedDataSource() {
        return SHARED_DS;
    }

    /**
     * A DataSource that always returns the same underlying physical connection
     * (with {@code close()} suppressed).  Required for the {@code fake_now}
     * tests because {@code set absurd.fake_now} is session-scoped: it must
     * apply to every connection the client opens.  Mirrors the Go tests'
     * {@code db.SetMaxOpenConns(1)}.
     */
    protected SingleConnectionDataSource singleConnectionDataSource() {
        return new SingleConnectionDataSource(JDBC_URL, JDBC_USER, JDBC_PASSWORD);
    }

    // ---- raw SQL inspection helpers (mirror Go parity_test.go) -------------

    protected static void setFakeNow(Connection c, Instant ts) throws SQLException {
        // SET does not accept JDBC parameter placeholders, so use set_config.
        // is_local=false makes it session-scoped, matching `set absurd.fake_now`.
        String value = (ts == null) ? "" : ts.toString();
        try (PreparedStatement ps = c.prepareStatement("select set_config('absurd.fake_now', ?, false)")) {
            ps.setString(1, value);
            ps.executeQuery();
        }
    }

    protected static TaskRow fetchTaskRow(Connection c, String queue, String taskID) throws SQLException {
        String q = "select state, attempts, headers, retry_strategy, cancellation, cancelled_at "
                + "from absurd.t_" + queue + " where task_id = ?";
        try (PreparedStatement ps = c.prepareStatement(q)) {
            ps.setObject(1, UUID.fromString(taskID));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new AssertionError("task row not found: " + taskID);
                }
                String state = rs.getString(1);
                int attempts = rs.getInt(2);
                String headers = rs.getString(3);
                boolean headersNull = rs.wasNull();
                String retry = rs.getString(4);
                boolean retryNull = rs.wasNull();
                String cancellation = rs.getString(5);
                boolean cancellationNull = rs.wasNull();
                java.sql.Timestamp cancelledAt = rs.getTimestamp(6);
                boolean cancelledAtNull = rs.wasNull();
                return new TaskRow(
                        state, attempts,
                        headersNull ? null : Json.parse(Json.defaultMapper(), headers),
                        retryNull ? null : Json.parse(Json.defaultMapper(), retry),
                        cancellationNull ? null : Json.parse(Json.defaultMapper(), cancellation),
                        cancelledAtNull ? null : cancelledAt.toInstant());
            }
        }
    }

    protected record TaskRow(String state, int attempts, JsonNode headers,
                             JsonNode retryStrategy, JsonNode cancellation,
                             Instant cancelledAt) {}

    protected static JsonNode fetchFailure(Connection c, String queue, String runID) throws SQLException {
        String q = "select failure_reason from absurd.r_" + queue + " where run_id = ?";
        try (PreparedStatement ps = c.prepareStatement(q)) {
            ps.setObject(1, UUID.fromString(runID));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new AssertionError("run row not found: " + runID);
                }
                String raw = rs.getString(1);
                boolean wasNull = rs.wasNull();
                return wasNull ? null : Json.parse(Json.defaultMapper(), raw);
            }
        }
    }

    protected static int countTasks(Connection c, String queue) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select count(*) from absurd.t_" + queue);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    protected static int countCheckpoints(Connection c, String queue, String taskID) throws SQLException {
        String q = "select count(*) from absurd.c_" + queue + " where task_id = ?";
        try (PreparedStatement ps = c.prepareStatement(q)) {
            ps.setObject(1, UUID.fromString(taskID));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    protected static JsonNode fetchCheckpointState(Connection c, String queue, String taskID, String checkpointName)
            throws SQLException {
        String q = "select state from absurd.c_" + queue
                + " where task_id = ? and checkpoint_name = ?";
        try (PreparedStatement ps = c.prepareStatement(q)) {
            ps.setObject(1, UUID.fromString(taskID));
            ps.setString(2, checkpointName);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String raw = rs.getString(1);
                return rs.wasNull() ? null : Json.parse(Json.defaultMapper(), raw);
            }
        }
    }

    protected static int cleanupTasks(Connection c, String queue, int ttlSeconds, int limit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT absurd.cleanup_tasks(?, ?, ?)")) {
            ps.setString(1, queue);
            ps.setInt(2, ttlSeconds);
            ps.setInt(3, limit);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    protected record RunRow(String state, Instant availableAt, String failureReason) {}

    protected static RunRow fetchRunRow(Connection c, String queue, String runID) throws SQLException {
        String q = "select state, available_at, failure_reason from absurd.r_" + queue + " where run_id = ?";
        try (PreparedStatement ps = c.prepareStatement(q)) {
            ps.setObject(1, UUID.fromString(runID));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String state = rs.getString(1);
                java.sql.Timestamp avail = rs.getTimestamp(2);
                boolean availNull = rs.wasNull();
                String fr = rs.getString(3);
                boolean frNull = rs.wasNull();
                return new RunRow(state, availNull ? null : avail.toInstant(), frNull ? null : fr);
            }
        }
    }

    // ---- single-connection DataSource --------------------------------------

    /**
     * A DataSource backed by one physical connection, returned (wrapped to
     * suppress {@code close()}) for every {@link #getConnection()} call.
     */
    protected static final class SingleConnectionDataSource implements DataSource, AutoCloseable {
        private final Connection real;
        private final Connection proxy;

        SingleConnectionDataSource(String url, String user, String pw) {
            try {
                PGSimpleDataSource ds = new PGSimpleDataSource();
                ds.setUrl(url);
                ds.setUser(user);
                ds.setPassword(pw);
                this.real = ds.getConnection();
            } catch (SQLException e) {
                throw new RuntimeException("failed to open single connection to " + url, e);
            }
            this.proxy = nonClosing(real);
        }

        @Override
        public Connection getConnection() {
            return proxy;
        }

        @Override
        public Connection getConnection(String username, String password) {
            return getConnection();
        }

        @Override
        public void close() {
            try {
                real.close();
            } catch (SQLException ignored) {
            }
        }

        @Override
        public <T> T unwrap(Class<T> iface) { throw new UnsupportedOperationException(); }
        @Override
        public boolean isWrapperFor(Class<?> iface) { return false; }

        @Override
        public java.io.PrintWriter getLogWriter() { return null; }
        @Override
        public void setLogWriter(java.io.PrintWriter out) {}
        @Override
        public void setLoginTimeout(int seconds) {}
        @Override
        public int getLoginTimeout() { return 0; }
        @Override
        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getLogger("SingleConnectionDataSource");
        }

        private static Connection nonClosing(Connection real) {
            return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (p, method, args) -> {
                        switch (method.getName()) {
                            case "close": return null;
                            case "isWrapperFor": return false;
                            case "unwrap":
                                throw new SQLException("not a wrapper");
                            default:
                                return method.invoke(real, args);
                        }
                    });
        }
    }
}
