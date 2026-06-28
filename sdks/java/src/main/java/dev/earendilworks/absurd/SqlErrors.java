package dev.earendilworks.absurd;

import dev.earendilworks.absurd.AbsurdException;
import dev.earendilworks.absurd.CancelledException;
import dev.earendilworks.absurd.FailedRunException;
import org.postgresql.util.PSQLException;

import java.sql.SQLException;

/**
 * Maps Postgres SQL states raised by the absurd stored procedures to SDK
 * exceptions.  {@code AB001} =&gt; cancelled, {@code AB002} =&gt; already failed.
 */
public final class SqlErrors {

    private SqlErrors() {}

    public static final String STATE_CANCELLED = "AB001";
    public static final String STATE_FAILED_RUN = "AB002";

    public static RuntimeException map(Throwable t) {
        SQLException sql = asSqlException(t);
        if (sql != null) {
            String state = sql.getSQLState();
            if (STATE_CANCELLED.equals(state)) {
                return new CancelledException(sql.getMessage());
            }
            if (STATE_FAILED_RUN.equals(state)) {
                return new FailedRunException(sql.getMessage());
            }
            if (sql instanceof PSQLException) {
                return new AbsurdException(sql.getMessage(), sql);
            }
            return new AbsurdException(sql.getMessage(), sql);
        }
        if (t instanceof RuntimeException r) {
            return r;
        }
        return new AbsurdException(t.getMessage(), t);
    }

    /** Returns true if the mapped error is a terminal-state (cancelled/failed) error. */
    public static boolean isTerminalState(Throwable t) {
        SQLException sql = asSqlException(t);
        return sql != null && (STATE_CANCELLED.equals(sql.getSQLState()) || STATE_FAILED_RUN.equals(sql.getSQLState()));
    }

    public static SQLException asSqlException(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof SQLException s) {
                return s;
            }
            cur = cur.getCause();
        }
        return null;
    }
}
