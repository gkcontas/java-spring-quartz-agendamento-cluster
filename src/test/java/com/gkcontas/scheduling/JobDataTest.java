package com.gkcontas.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gkcontas.scheduling.probe.ProbeJob;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.JobPersistenceException;
import org.quartz.TriggerBuilder;

/**
 * With useProperties=true the store refuses anything but Strings in the JobDataMap.
 * Without it, the map is Java-serialized into a BYTEA column, and the next deploy that
 * changes one of those classes cannot read its own schedule back.
 */
class JobDataTest extends IntegrationTestBase {

    @Test
    void nonStringJobDataIsRefusedBeforeReachingTheDatabase() {
        JobDetail job = JobBuilder.newJob(ProbeJob.class).withIdentity("object-data", "probe")
                .usingJobData(new org.quartz.JobDataMap(java.util.Map.of("dueDate", LocalDate.of(2026, 12, 1))))
                .build();

        assertThatThrownBy(() -> scheduler.scheduleJob(job,
                TriggerBuilder.newTrigger().forJob(job).startNow().build()))
                .isInstanceOf(JobPersistenceException.class)
                .hasMessageContaining("Strings");
        assertThat(jdbc.queryForObject("select count(*) from qrtz_job_details where job_name = 'object-data'",
                Integer.class)).isZero();
    }

    @Test
    void stringJobDataRoundTripsThroughTheStore() throws Exception {
        JobDetail job = JobBuilder.newJob(ProbeJob.class).withIdentity("string-data", "probe")
                .usingJobData(ProbeJob.DURATION_MS, "1500").storeDurably().build();
        scheduler.addJob(job, false);

        assertThat(scheduler.getJobDetail(JobKey.jobKey("string-data", "probe")).getJobDataMap()
                .getString(ProbeJob.DURATION_MS)).isEqualTo("1500");
    }
}
