package com.gkcontas.scheduling.execution;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ExecutionSummaryService {

    private final JdbcTemplate jdbc;

    record Row(String node, Instant scheduledAt, Instant startedAt, Instant finishedAt, boolean recovering) {
    }

    public List<Row> rows(String job) {
        return jdbc.query("""
                select node, scheduled_at, started_at, finished_at, recovering
                from job_execution where job_name = ? order by started_at, id
                """, (rs, i) -> new Row(rs.getString(1), rs.getTimestamp(2).toInstant(), rs.getTimestamp(3).toInstant(),
                rs.getTimestamp(4) == null ? null : rs.getTimestamp(4).toInstant(), rs.getBoolean(5)), job);
    }

    public ExecutionSummary summarize(String job, Duration period) {
        List<Row> rows = rows(job);
        Map<Instant, Long> perScheduled = rows.stream()
                .collect(Collectors.groupingBy(Row::scheduledAt, TreeMap::new, Collectors.counting()));
        int duplicates = perScheduled.values().stream().mapToInt(c -> (int) (c - 1)).sum();
        int recovered = (int) rows.stream().filter(Row::recovering).count();
        int unfinished = (int) rows.stream().filter(r -> r.finishedAt() == null).count();

        int overlaps = 0;
        Instant busyUntil = null;
        for (Row row : rows.stream().filter(r -> r.finishedAt() != null).toList()) {
            if (busyUntil != null && row.startedAt().isBefore(busyUntil)) {
                overlaps++;
            }
            busyUntil = busyUntil == null || row.finishedAt().isAfter(busyUntil) ? row.finishedAt() : busyUntil;
        }

        Integer missed = null;
        if (period != null && perScheduled.size() > 1) {
            missed = 0;
            Instant previous = null;
            for (Instant scheduled : perScheduled.keySet()) {
                if (previous != null) {
                    long gap = Math.round((double) Duration.between(previous, scheduled).toMillis() / period.toMillis());
                    missed += (int) Math.max(0, gap - 1);
                }
                previous = scheduled;
            }
        }

        Map<String, Integer> byNode = rows.stream()
                .collect(Collectors.groupingBy(Row::node, TreeMap::new, Collectors.summingInt(r -> 1)));

        List<Long> lateness = new ArrayList<>(rows.stream().filter(r -> !r.recovering())
                .map(r -> Duration.between(r.scheduledAt(), r.startedAt()).toMillis()).toList());
        lateness.sort(Comparator.naturalOrder());

        return new ExecutionSummary(job, rows.size(), perScheduled.size(), duplicates, recovered, unfinished,
                overlaps, missed, byNode, percentile(lateness, 50), percentile(lateness, 99),
                lateness.isEmpty() ? null : lateness.getLast());
    }

    private static Long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) {
            return null;
        }
        int index = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, index));
    }

    public int clear(String job) {
        return job == null ? jdbc.update("delete from job_execution")
                : jdbc.update("delete from job_execution where job_name = ?", job);
    }
}
