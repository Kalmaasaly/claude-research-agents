package com.researchagents.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.researchagents.api.dto.Job;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Jobs in PostgreSQL; results and errors are stored as {@code jsonb}. */
@Component
@Profile("postgres")
public class JdbcJobStore implements JobStore {

    private static final String SUMMARY_COLUMNS =
            "id, owner, type, status, question, fact_check, created_at, started_at, finished_at, estimated_cost_usd";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcJobStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void insert(StoredJob job) {
        jdbc.sql("insert into job (id, owner, type, status, question, fact_check, created_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?)")
                .params(job.id(), job.owner(), job.type(), job.status().name(), job.question(), job.factCheck(),
                        JdbcTime.toTimestamp(job.createdAt()))
                .update();
    }

    @Override
    public void markRunning(String id, Instant at) {
        jdbc.sql("update job set status = 'RUNNING', started_at = ? where id = ?")
                .params(JdbcTime.toTimestamp(at), id).update();
    }

    @Override
    public void markSucceeded(String id, Instant at, JsonNode result, double estimatedCostUsd) {
        jdbc.sql("update job set status = 'SUCCEEDED', finished_at = ?, estimated_cost_usd = ?, "
                        + "result = cast(? as jsonb) where id = ?")
                .params(JdbcTime.toTimestamp(at), estimatedCostUsd, write(result), id).update();
    }

    @Override
    public void markFailed(String id, Instant at, JsonNode error) {
        jdbc.sql("update job set status = 'FAILED', finished_at = ?, error = cast(? as jsonb) where id = ?")
                .params(JdbcTime.toTimestamp(at), write(error), id).update();
    }

    @Override
    public Optional<StoredJob> find(String id) {
        return jdbc.sql("select " + SUMMARY_COLUMNS + ", result::text as result, error::text as error "
                        + "from job where id = ?")
                .param(id).query((rs, row) -> map(rs, true)).optional();
    }

    @Override
    public List<StoredJob> findByOwner(String owner, int limit) {
        return jdbc.sql("select " + SUMMARY_COLUMNS + " from job where owner is not distinct from cast(? as varchar) "
                        + "order by created_at desc limit ?")
                .params(owner, limit).query((rs, row) -> map(rs, false)).list();
    }

    @Override
    public int deleteFinishedBefore(Instant cutoff) {
        return jdbc.sql("delete from job where finished_at < ?").param(JdbcTime.toTimestamp(cutoff)).update();
    }

    @Override
    public int failUnfinished(Instant at, JsonNode error) {
        return jdbc.sql("update job set status = 'FAILED', finished_at = ?, error = cast(? as jsonb) "
                        + "where status in ('QUEUED', 'RUNNING')")
                .params(JdbcTime.toTimestamp(at), write(error)).update();
    }

    private StoredJob map(ResultSet rs, boolean withOutcome) throws SQLException {
        Object factCheck = rs.getObject("fact_check");
        Object cost = rs.getObject("estimated_cost_usd");
        return new StoredJob(rs.getString("id"), rs.getString("owner"), rs.getString("type"),
                Job.Status.valueOf(rs.getString("status")), rs.getString("question"),
                factCheck == null ? null : (Boolean) factCheck,
                JdbcTime.toInstant(rs.getTimestamp("created_at")), JdbcTime.toInstant(rs.getTimestamp("started_at")),
                JdbcTime.toInstant(rs.getTimestamp("finished_at")),
                cost == null ? null : ((Number) cost).doubleValue(),
                withOutcome ? read(rs.getString("result")) : null,
                withOutcome ? read(rs.getString("error")) : null);
    }

    private String write(JsonNode node) {
        try {
            return node == null ? null : json.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize a job outcome", e);
        }
    }

    private JsonNode read(String text) {
        try {
            return text == null ? null : json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read a stored job outcome", e);
        }
    }
}
