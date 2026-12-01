package com.gkcontas.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gkcontas.scheduling.probe.CreateScheduleRequest;
import com.gkcontas.scheduling.probe.MisfirePolicy;
import com.gkcontas.scheduling.probe.ScheduleService;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A trigger that starts in the past owes every firing since then, exactly like a
 * trigger whose whole cluster was down. Hourly cron, five hours back: five missed
 * firings and no regular one inside the test window.
 */
class MisfirePolicyTest extends IntegrationTestBase {

    private static final String HOURLY = "0 0 * * * ?";

    @Autowired
    ScheduleService schedules;

    @BeforeEach
    void start() throws Exception {
        scheduler.start();
    }

    private void backdated(String name, String cron, MisfirePolicy policy, Duration back) throws Exception {
        schedules.create(new CreateScheduleRequest(name, cron, policy, 0, false, false), Instant.now().minus(back));
    }

    @Test
    void ignoreMisfiresRunsEveryMissedFiringFireOnceNowRunsOneDoNothingRunsNone() throws Exception {
        backdated("misfire-ignore", HOURLY, MisfirePolicy.IGNORE_MISFIRES, Duration.ofHours(5).plusMinutes(1));
        backdated("misfire-once", HOURLY, MisfirePolicy.FIRE_ONCE_NOW, Duration.ofHours(5).plusMinutes(1));
        backdated("misfire-nothing", HOURLY, MisfirePolicy.DO_NOTHING, Duration.ofHours(5).plusMinutes(1));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(summary("misfire-ignore").executions()).isEqualTo(5);
            assertThat(summary("misfire-once").executions()).isEqualTo(1);
        });
        // the misfire handler has already processed all three triggers by now
        assertThat(summary("misfire-nothing").executions()).isZero();
        assertThat(summary("misfire-ignore").distinctScheduledTimes()).isEqualTo(5);
        assertThat(schedules.get("probe", "misfire-nothing").nextFireTime()).isAfter(Instant.now());
    }

    @Test
    void latenessBelowTheMisfireThresholdIsNotAMisfireSoDoNothingStillRunsTheMissedFirings() throws Exception {
        Instant created = Instant.now();
        // every second, 6 s back: late by less than the 10 s threshold
        backdated("late-but-not-misfired", "* * * * * ?", MisfirePolicy.DO_NOTHING, Duration.ofSeconds(6));
        // same policy, 30 s back: beyond the threshold, the past is dropped
        backdated("misfired", "* * * * * ?", MisfirePolicy.DO_NOTHING, Duration.ofSeconds(30));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(countScheduledBefore("late-but-not-misfired", created)).isGreaterThanOrEqualTo(5));
        await().atMost(Duration.ofSeconds(15)).until(() -> summary("misfired").executions() > 0);
        assertThat(countScheduledBefore("misfired", created)).isZero();
    }

    private int countScheduledBefore(String job, Instant instant) {
        return jdbc.queryForObject("select count(*) from job_execution where job_name = ? and scheduled_at < ?",
                Integer.class, job, java.sql.Timestamp.from(instant));
    }
}
