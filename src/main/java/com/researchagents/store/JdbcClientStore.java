package com.researchagents.store;

import com.researchagents.access.ApiClient;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Callers in PostgreSQL. */
@Component
@Profile("postgres")
public class JdbcClientStore implements ClientStore {

    private static final String COLUMNS =
            "id, key_sha256, requests_per_minute, max_concurrent, daily_budget_usd, active, created_at";

    private final JdbcClient jdbc;

    public JdbcClientStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ApiClient> findActiveByKeySha256(String keySha256) {
        return jdbc.sql("select " + COLUMNS + " from api_client where key_sha256 = ? and active")
                .param(keySha256).query(JdbcClientStore::map).optional();
    }

    @Override
    public Optional<ApiClient> find(String id) {
        return jdbc.sql("select " + COLUMNS + " from api_client where id = ?")
                .param(id).query(JdbcClientStore::map).optional();
    }

    @Override
    public List<ApiClient> findAll() {
        return jdbc.sql("select " + COLUMNS + " from api_client order by id").query(JdbcClientStore::map).list();
    }

    @Override
    public void insert(ApiClient client) {
        try {
            jdbc.sql("insert into api_client (" + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?)")
                    .params(client.id(), client.keySha256(), client.requestsPerMinute(), client.maxConcurrent(),
                            client.dailyBudgetUsd(), client.active(), JdbcTime.toTimestamp(client.createdAt()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new DuplicateException("A client with the id \"" + client.id() + "\" or the same key already exists.");
        }
    }

    @Override
    public void update(ApiClient client) {
        jdbc.sql("""
                update api_client set key_sha256 = ?, requests_per_minute = ?, max_concurrent = ?,
                    daily_budget_usd = ?, active = ?
                where id = ?""")
                .params(client.keySha256(), client.requestsPerMinute(), client.maxConcurrent(),
                        client.dailyBudgetUsd(), client.active(), client.id())
                .update();
    }

    private static ApiClient map(ResultSet rs, int row) throws SQLException {
        return new ApiClient(rs.getString("id"), rs.getString("key_sha256"), rs.getInt("requests_per_minute"),
                rs.getInt("max_concurrent"), rs.getDouble("daily_budget_usd"), rs.getBoolean("active"),
                JdbcTime.toInstant(rs.getTimestamp("created_at")));
    }
}
