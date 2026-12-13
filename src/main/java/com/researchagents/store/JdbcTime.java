package com.researchagents.store;

import java.sql.Timestamp;
import java.time.Instant;

/** Converts between {@link Instant} and {@code timestamptz} columns. */
final class JdbcTime {

    private JdbcTime() {
    }

    static Timestamp toTimestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
