package com.gkcontas.scheduling.probe;

import com.gkcontas.scheduling.SchedulingProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.quartz.CronExpression;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.ObjectAlreadyExistsException;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.matchers.GroupMatcher;
import org.springframework.stereotype.Service;

/**
 * Runtime scheduling through the Quartz API. Whatever is done here lives in the
 * database, so it survives restarts and is seen by every node of the cluster.
 */
@Service
@RequiredArgsConstructor
public class ScheduleService {

    public static final String PROBE_GROUP = "probe";

    private final Scheduler scheduler;
    private final SchedulingProperties properties;

    public ScheduleView create(CreateScheduleRequest request) throws SchedulerException {
        return create(request, Instant.now());
    }

    /** {@code startAt} in the past makes the trigger owe every firing since then: a misfire on demand. */
    public ScheduleView create(CreateScheduleRequest request, Instant startAt) throws SchedulerException {
        validCron(request.cron());
        JobDetail job = JobBuilder.newJob(request.serial() ? SerialProbeJob.class : ProbeJob.class)
                .withIdentity(request.name(), PROBE_GROUP)
                .usingJobData(ProbeJob.DURATION_MS, String.valueOf(request.durationMs()))
                .requestRecovery(request.recoverable())
                .build();
        Trigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(request.name(), PROBE_GROUP)
                .forJob(job)
                .withSchedule(cron(request.cron(), request.misfirePolicy()))
                .startAt(Date.from(startAt))
                .build();
        try {
            scheduler.scheduleJob(job, trigger);
        } catch (ObjectAlreadyExistsException e) {
            throw new ScheduleConflictException("schedule " + PROBE_GROUP + "/" + request.name() + " already exists");
        }
        return get(PROBE_GROUP, request.name());
    }

    public List<ScheduleView> list() throws SchedulerException {
        List<ScheduleView> views = new ArrayList<>();
        for (String group : scheduler.getTriggerGroupNames()) {
            for (TriggerKey key : scheduler.getTriggerKeys(GroupMatcher.triggerGroupEquals(group))) {
                views.add(view(scheduler.getTrigger(key)));
            }
        }
        return views;
    }

    public ScheduleView get(String group, String name) throws SchedulerException {
        return view(trigger(group, name));
    }

    /**
     * Swaps the trigger, keeping its misfire policy. The job and its data stay as they
     * are; the new trigger starts now, so the change never produces a burst of misfires.
     */
    public ScheduleView reschedule(String group, String name, String newCron) throws SchedulerException {
        validCron(newCron);
        Trigger current = trigger(group, name);
        if (!(current instanceof CronTrigger cronTrigger)) {
            throw new ScheduleConflictException("schedule " + group + "/" + name + " is not a cron schedule");
        }
        Trigger replacement = cronTrigger.getTriggerBuilder()
                .withSchedule(cron(newCron, MisfirePolicy.of(cronTrigger.getMisfireInstruction())))
                .startNow()
                .build();
        scheduler.rescheduleJob(current.getKey(), replacement);
        return get(group, name);
    }

    public ScheduleView pause(String group, String name) throws SchedulerException {
        scheduler.pauseTrigger(trigger(group, name).getKey());
        return get(group, name);
    }

    public ScheduleView resume(String group, String name) throws SchedulerException {
        scheduler.resumeTrigger(trigger(group, name).getKey());
        return get(group, name);
    }

    /** Fires the job once now on whichever node acquires it, without touching its trigger. */
    public void runNow(String group, String name) throws SchedulerException {
        scheduler.triggerJob(trigger(group, name).getJobKey());
    }

    public void delete(String group, String name) throws SchedulerException {
        scheduler.deleteJob(trigger(group, name).getJobKey());
    }

    private CronScheduleBuilder cron(String expression, MisfirePolicy policy) {
        return policy.apply(CronScheduleBuilder.cronSchedule(expression).inTimeZone(
                java.util.TimeZone.getTimeZone(properties.timeZone())));
    }

    private static void validCron(String expression) {
        if (!CronExpression.isValidExpression(expression)) {
            throw new IllegalArgumentException("cron '" + expression + "' is not a valid Quartz cron expression");
        }
    }

    private Trigger trigger(String group, String name) throws SchedulerException {
        Trigger trigger = scheduler.getTrigger(TriggerKey.triggerKey(name, group));
        if (trigger == null) {
            throw new ScheduleNotFoundException(group, name);
        }
        return trigger;
    }

    private ScheduleView view(Trigger trigger) throws SchedulerException {
        JobKey jobKey = trigger.getJobKey();
        JobDetail job = scheduler.getJobDetail(jobKey);
        Map<String, String> data = new TreeMap<>();
        job.getJobDataMap().forEach((k, v) -> data.put(k, String.valueOf(v)));
        String cron = trigger instanceof CronTrigger c ? c.getCronExpression() : null;
        String zone = trigger instanceof CronTrigger c ? c.getTimeZone().getID() : null;
        String policy = trigger instanceof CronTrigger ? MisfirePolicy.of(trigger.getMisfireInstruction()).name()
                : String.valueOf(trigger.getMisfireInstruction());
        return new ScheduleView(trigger.getKey().getGroup(), trigger.getKey().getName(),
                job.getJobClass().getSimpleName(), cron, zone, policy,
                scheduler.getTriggerState(trigger.getKey()).name(), instant(trigger.getNextFireTime()),
                instant(trigger.getPreviousFireTime()), job.isConcurrentExecutionDisallowed(), job.requestsRecovery(),
                data);
    }

    private static Instant instant(Date date) {
        return date == null ? null : date.toInstant();
    }
}
