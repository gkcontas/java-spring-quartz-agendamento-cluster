package com.gkcontas.scheduling.declared;

import com.gkcontas.scheduling.SchedulingProperties;
import com.gkcontas.scheduling.SchedulingProperties.ReconcileMode;
import com.gkcontas.scheduling.probe.MisfirePolicy;
import com.gkcontas.scheduling.settlement.SettlementJob;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.CronScheduleBuilder;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.ObjectAlreadyExistsException;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Applies the jobs declared in code to the shared job store on startup.
 *
 * <p>The database outlives every deploy and is also changed at runtime through the API,
 * so "apply the code" has two wrong answers: always overwrite (a deploy silently undoes
 * an operator's reschedule) and never overwrite (a cron fixed in code never takes
 * effect). The versioned mode overwrites only when the declared version is newer than
 * the one stored with the job.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeclaredJobsReconciler implements ApplicationRunner {

    public static final String GROUP = "declared";
    public static final String VERSION = "definitionVersion";

    public enum Result {
        CREATED, UPDATED, KEPT, KEPT_NEWER_IN_DATABASE
    }

    private final Scheduler scheduler;
    private final SchedulingProperties properties;

    public List<DeclaredJob> declared() {
        SchedulingProperties.Settlement settlement = properties.settlement();
        return List.of(new DeclaredJob(SettlementJob.NAME, SettlementJob.class, settlement.cron(),
                settlement.definitionVersion(), true, MisfirePolicy.FIRE_ONCE_NOW));
    }

    @Override
    public void run(ApplicationArguments args) throws SchedulerException {
        reconcile(declared(), properties.declaredJobs().mode())
                .forEach((name, result) -> log.info("declared job {}: {}", name, result));
    }

    public Map<String, Result> reconcile(List<DeclaredJob> jobs, ReconcileMode mode) throws SchedulerException {
        Map<String, Result> results = new LinkedHashMap<>();
        for (DeclaredJob job : jobs) {
            results.put(job.name(), reconcile(job, mode));
        }
        return results;
    }

    private Result reconcile(DeclaredJob declared, ReconcileMode mode) throws SchedulerException {
        JobDetail job = JobBuilder.newJob(declared.jobClass())
                .withIdentity(declared.name(), GROUP)
                .usingJobData(VERSION, String.valueOf(declared.version()))
                .requestRecovery(declared.recoverable())
                .build();
        Trigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(declared.name(), GROUP)
                .forJob(job)
                .withSchedule(declared.misfirePolicy().apply(CronScheduleBuilder.cronSchedule(declared.cron())
                        .inTimeZone(TimeZone.getTimeZone(properties.timeZone()))))
                .build();

        JobDetail stored = scheduler.getJobDetail(JobKey.jobKey(declared.name(), GROUP));
        if (stored == null) {
            try {
                scheduler.scheduleJob(job, trigger);
                return Result.CREATED;
            } catch (ObjectAlreadyExistsException e) {
                // another node of the cluster created it between our read and our insert
                stored = scheduler.getJobDetail(job.getKey());
            }
        }

        int storedVersion = stored.getJobDataMap().containsKey(VERSION)
                ? Integer.parseInt(stored.getJobDataMap().getString(VERSION)) : 0;
        boolean overwrite = switch (mode) {
            case ALWAYS_OVERWRITE -> true;
            case NEVER_OVERWRITE -> false;
            case VERSIONED -> declared.version() > storedVersion;
        };
        if (overwrite) {
            scheduler.scheduleJob(job, Set.of(trigger), true);
            return Result.UPDATED;
        }
        return storedVersion > declared.version() ? Result.KEPT_NEWER_IN_DATABASE : Result.KEPT;
    }
}
