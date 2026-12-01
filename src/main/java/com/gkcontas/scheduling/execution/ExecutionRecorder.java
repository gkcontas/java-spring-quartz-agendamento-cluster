package com.gkcontas.scheduling.execution;

import java.sql.Timestamp;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Writes outside any transaction on purpose: the start row must be committed before
 * the work begins, or a node killed mid-run would leave no trace of the attempt.
 */
@Component
@RequiredArgsConstructor
public class ExecutionRecorder {

    private final JdbcTemplate jdbc;

    public long start(Engine engine, String jobName, String node, Instant scheduledAt, boolean recovering) {
        return jdbc.queryForObject("""
                insert into job_execution (engine, job_name, node, scheduled_at, started_at, recovering, outcome)
                values (?, ?, ?, ?, clock_timestamp(), ?, 'RUNNING') returning id
                """, Long.class, engine.name(), jobName, node, Timestamp.from(scheduledAt), recovering);
    }

    public void finish(long id, Outcome outcome) {
        jdbc.update("update job_execution set finished_at = clock_timestamp(), outcome = ? where id = ?",
                outcome.name(), id);
    }
}
