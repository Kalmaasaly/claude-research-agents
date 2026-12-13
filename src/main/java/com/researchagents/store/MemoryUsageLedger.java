package com.researchagents.store;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Charges in memory, for local development: lost when the service stops. */
@Component
@Profile("!postgres")
public class MemoryUsageLedger implements UsageLedger {

    private final List<Charge> charges = new CopyOnWriteArrayList<>();

    @Override
    public void record(Charge charge) {
        charges.add(charge);
    }

    @Override
    public double spent(String clientId, Instant from, Instant to) {
        return round(charges.stream()
                .filter(charge -> Objects.equals(charge.clientId(), clientId) && within(charge, from, to))
                .mapToDouble(Charge::costUsd).sum());
    }

    @Override
    public double spentByAll(Instant from, Instant to) {
        return round(charges.stream().filter(charge -> within(charge, from, to)).mapToDouble(Charge::costUsd).sum());
    }

    @Override
    public List<DailyUsage> daily(LocalDate from, LocalDate to) {
        Map<String, long[]> requests = new TreeMap<>();
        Map<String, Double> costs = new TreeMap<>();
        for (Charge charge : charges) {
            LocalDate day = LocalDate.ofInstant(charge.chargedAt(), ZoneOffset.UTC);
            if (day.isBefore(from) || day.isAfter(to)) {
                continue;
            }
            String key = day + "\u0000" + (charge.clientId() == null ? "" : charge.clientId());
            requests.computeIfAbsent(key, k -> new long[1])[0]++;
            costs.merge(key, charge.costUsd(), Double::sum);
        }
        List<DailyUsage> result = new ArrayList<>();
        requests.forEach((key, count) -> {
            String[] parts = key.split("\u0000", -1);
            result.add(new DailyUsage(LocalDate.parse(parts[0]), parts[1].isEmpty() ? null : parts[1], count[0],
                    round(costs.get(key))));
        });
        result.sort(Comparator.comparing(DailyUsage::day)
                .thenComparing(usage -> usage.clientId() == null ? "" : usage.clientId()));
        return result;
    }

    private static boolean within(Charge charge, Instant from, Instant to) {
        return !charge.chargedAt().isBefore(from) && charge.chargedAt().isBefore(to);
    }

    private static double round(double usd) {
        return Math.round(usd * 10_000) / 10_000.0;
    }
}
