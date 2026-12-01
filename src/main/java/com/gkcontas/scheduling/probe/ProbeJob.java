package com.gkcontas.scheduling.probe;

import com.gkcontas.scheduling.execution.Engine;
import com.gkcontas.scheduling.execution.ExecutionRecorder;
import com.gkcontas.scheduling.execution.Outcome;
import java.time.Instant;
import org.quartz.InterruptableJob;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;

/**
 * Records its execution and sleeps for {@code durationMs}. Concurrent: two firings of the
 * same job may run at the same time, on the same node or on different ones.
 *
 * <p>Quartz creates a new instance per execution through Spring's job factory, so the
 * constructor is injected like any bean.
 */
public class ProbeJob implements InterruptableJob {

    public static final String DURATION_MS = "durationMs";

    private final ExecutionRecorder recorder;
    private volatile Thread worker;

    public ProbeJob(ExecutionRecorder recorder) {
        this.recorder = recorder;
    }

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        worker = Thread.currentThread();
        JobDataMap data = context.getMergedJobDataMap();
        long id = recorder.start(Engine.QUARTZ, context.getJobDetail().getKey().getName(), node(context),
                scheduledAt(context), context.isRecovering());
        try {
            long duration = data.containsKey(DURATION_MS) ? Long.parseLong(data.getString(DURATION_MS)) : 0;
            Thread.sleep(duration);
            recorder.finish(id, Outcome.SUCCEEDED);
        } catch (InterruptedException e) {
            recorder.finish(id, Outcome.INTERRUPTED);
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            recorder.finish(id, Outcome.FAILED);
            throw new JobExecutionException(e);
        }
    }

    @Override
    public void interrupt() {
        Thread current = worker;
        if (current != null) {
            current.interrupt();
        }
    }

    static String node(JobExecutionContext context) throws JobExecutionException {
        try {
            return context.getScheduler().getSchedulerInstanceId();
        } catch (SchedulerException e) {
            throw new JobExecutionException(e);
        }
    }

    /**
     * A recovery runs on a one-shot trigger created by the node that noticed the failure;
     * the time the original trigger was meant to fire is carried in the job data.
     */
    static Instant scheduledAt(JobExecutionContext context) {
        JobDataMap data = context.getMergedJobDataMap();
        String original = Scheduler.FAILED_JOB_ORIGINAL_TRIGGER_SCHEDULED_FIRETIME_IN_MILLISECONDS;
        if (context.isRecovering() && data.containsKey(original)) {
            return Instant.ofEpochMilli(Long.parseLong(data.getString(original)));
        }
        return context.getScheduledFireTime().toInstant();
    }
}
