package com.gkcontas.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gkcontas.scheduling.declared.DeclaredJobsReconciler;
import com.gkcontas.scheduling.probe.CreateScheduleRequest;
import com.gkcontas.scheduling.probe.MisfirePolicy;
import com.gkcontas.scheduling.probe.ScheduleService;
import com.gkcontas.scheduling.settlement.SettlementJob;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Leaves in the database exactly what a node killed mid-execution leaves: a scheduler
 * row whose check-in stopped and fired-trigger rows still EXECUTING under its name.
 * The surviving node must notice on its next check-in and re-run what asked for it.
 * The real kill -9 across three processes is in the README measurements.
 */
class ClusterRecoveryTest extends IntegrationTestBase {

    private static final String GHOST = "ghost-node";

    @Autowired
    ScheduleService schedules;

    @Autowired
    DeclaredJobsReconciler reconciler;

    @Test
    void survivingNodeRecoversOnlyTheJobsThatRequestRecoveryAndSettlementFinishesWithoutDoubleSettling()
            throws Exception {
        Instant scheduledAt = Instant.now().minusSeconds(20).truncatedTo(ChronoUnit.SECONDS);
        schedules.create(new CreateScheduleRequest("recoverable-probe", "0 0 * * * ?", MisfirePolicy.FIRE_ONCE_NOW,
                0, true, true));
        schedules.create(new CreateScheduleRequest("lost-probe", "0 0 * * * ?", MisfirePolicy.FIRE_ONCE_NOW,
                0, false, false));
        reconciler.run(null);

        jdbc.update("truncate payment");
        jdbc.update("""
                insert into payment (amount, status) select 10.00, 'PENDING' from generate_series(1, 1000)
                """);
        // the dead node had committed three batches of 100 before dying
        jdbc.update("""
                update payment set status = 'SETTLED', settled_by = ?, settled_at = now(), settle_count = 1
                where id in (select id from payment order by id limit 300)
                """, GHOST);

        crashedWhileExecuting("probe", "recoverable-probe", scheduledAt, true, true);
        crashedWhileExecuting("probe", "lost-probe", scheduledAt, false, false);
        crashedWhileExecuting(DeclaredJobsReconciler.GROUP, SettlementJob.NAME, scheduledAt, true, true);
        jdbc.update("""
                insert into qrtz_scheduler_state (sched_name, instance_name, last_checkin_time, checkin_interval)
                values ('scheduling-cluster', ?, ?, 5000)
                """, GHOST, Instant.now().minusSeconds(60).toEpochMilli());

        Instant started = Instant.now();
        scheduler.start();

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(summary("recoverable-probe").recoveredRuns()).isEqualTo(1);
            assertThat(summary(SettlementJob.NAME).recoveredRuns()).isEqualTo(1);
            assertThat(summary(SettlementJob.NAME).unfinished()).isZero();
        });
        Duration toRecover = Duration.between(started, jdbc.queryForObject(
                "select min(started_at) from job_execution where recovering", java.sql.Timestamp.class).toInstant());
        assertThat(toRecover).isLessThan(Duration.ofSeconds(10));

        // the recovery carries the time the original firing was meant for
        assertThat(jdbc.queryForObject("select scheduled_at from job_execution where job_name = 'recoverable-probe'",
                java.sql.Timestamp.class).toInstant()).isEqualTo(scheduledAt);
        assertThat(summary("lost-probe").executions()).isZero();

        Map<String, Object> payments = jdbc.queryForMap("""
                select count(*) filter (where status = 'PENDING') as pending,
                       count(*) filter (where settle_count > 1) as twice,
                       count(*) filter (where settled_by = 'ghost-node') as by_ghost,
                       count(*) filter (where settled_by = 'test-node') as by_survivor
                from payment
                """);
        assertThat(payments).containsEntry("pending", 0L).containsEntry("twice", 0L)
                .containsEntry("by_ghost", 300L).containsEntry("by_survivor", 700L);

        // the dead node is gone from the cluster and its serial job is no longer blocked
        assertThat(jdbc.queryForObject("select count(*) from qrtz_scheduler_state where instance_name = ?",
                Integer.class, GHOST)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from qrtz_fired_triggers where instance_name = ?",
                Integer.class, GHOST)).isZero();
        assertThat(jdbc.queryForObject("select trigger_state from qrtz_triggers where trigger_name = ?",
                String.class, SettlementJob.NAME)).isEqualTo("WAITING");
    }

    private void crashedWhileExecuting(String group, String name, Instant scheduledAt, boolean serial,
            boolean recovery) {
        if (serial) {
            jdbc.update("update qrtz_triggers set trigger_state = 'BLOCKED' where trigger_name = ? and trigger_group = ?",
                    name, group);
        }
        jdbc.update("""
                insert into qrtz_fired_triggers (sched_name, entry_id, trigger_name, trigger_group, instance_name,
                    fired_time, sched_time, priority, state, job_name, job_group, is_nonconcurrent, requests_recovery)
                values ('scheduling-cluster', ?, ?, ?, ?, ?, ?, 5, 'EXECUTING', ?, ?, ?, ?)
                """, GHOST + "-" + name, name, group, GHOST, scheduledAt.plusMillis(15).toEpochMilli(),
                scheduledAt.toEpochMilli(), name, group, serial, recovery);
    }
}
