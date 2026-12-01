package com.gkcontas.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gkcontas.scheduling.probe.CreateScheduleRequest;
import com.gkcontas.scheduling.probe.MisfirePolicy;
import com.gkcontas.scheduling.probe.ScheduleService;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ConcurrencyTest extends IntegrationTestBase {

    @Autowired
    ScheduleService schedules;

    @Test
    void jobLongerThanItsIntervalOverlapsUnlessConcurrentExecutionIsDisallowed() throws Exception {
        schedules.create(new CreateScheduleRequest("overlapping", "* * * * * ?", MisfirePolicy.FIRE_ONCE_NOW,
                2500, false, false));
        schedules.create(new CreateScheduleRequest("serial", "* * * * * ?", MisfirePolicy.FIRE_ONCE_NOW,
                2500, true, false));
        scheduler.start();

        await().atMost(Duration.ofSeconds(20)).until(() -> summary("serial").executions() >= 3
                && summary("overlapping").overlaps() >= 2);
        scheduler.standby();

        assertThat(summary("overlapping").overlaps()).isGreaterThanOrEqualTo(2);
        assertThat(summary("serial").overlaps()).isZero();
        // the serial one keeps firing, but each firing waits for the previous one: it runs late
        assertThat(summary("serial").latenessMaxMs()).isGreaterThan(1000);
    }
}
