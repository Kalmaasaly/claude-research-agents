package com.researchagents.store;

import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Charges in PostgreSQL. */
@Component
@Profile("postgres")
public class JdbcUsageLedger implements UsageLedger {

    private final JdbcClient jdbc;

    public JdbcUsageLedger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(Charge charge) {
        jdbc.sql("insert into usage_charge (client_id, kind, reference, cost_usd, charged_at) values (?, ?, ?, ?, ?)")
                .params(charge.clientId(), charge.kind(), charge.reference(), charge.costUsd(),
                        JdbcTime.toTimestamp(charge.chargedAt()))
                .update();
    }

    @Override
    public double spent(String clientId, Instant from, Instant to) {
        return jdbc.sql("select coalesce(sum(cost_usd), 0) from usage_charge "
                        + "where client_id is not distinct from cast(? as varchar) and charged_at >= ? and charged_at < ?")
                .params(clientId, JdbcTime.toTimestamp(from), JdbcTime.toTimestamp(to))
                .query(Double.class).single();
    }

    @Override
    public double spentByAll(Instant from, Instant to) {
        return jdbc.sql("select coalesce(sum(cost_usd), 0) from usage_charge where charged_at >= ? and charged_at < ?")
                .params(JdbcTime.toTimestamp(from), JdbcTime.toTimestamp(to))
                .query(Double.class).single();
    }

    @Override
    public List<DailyUsage> daily(LocalDate from, LocalDate to) {
        return jdbc.sql("""
                select (charged_at at time zone 'UTC')::date as day, client_id, count(*) as requests,
                       sum(cost_usd) as cost_usd
                from usage_charge
                where charged_at >= ? and charged_at < ?
                group by 1, 2
                order by 1, coalesce(client_id, '')""")
                .params(JdbcTime.toTimestamp(from.atStartOfDay(java.time.ZoneOffset.UTC).toInstant()),
                        JdbcTime.toTimestamp(to.plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant()))
                .query((rs, row) -> new DailyUsage(((Date) rs.getObject("day")).toLocalDate(),
                        rs.getString("client_id"), rs.getLong("requests"),
                        Math.round(rs.getDouble("cost_usd") * 10_000) / 10_000.0))
                .list();
    }
}
