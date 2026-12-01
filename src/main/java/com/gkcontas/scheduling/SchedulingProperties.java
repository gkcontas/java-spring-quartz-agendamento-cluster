package com.gkcontas.scheduling;

import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param nodeId        label of this node; also the Quartz instanceId, so it must be unique in the cluster
 * @param timeZone      zone every cron expression is evaluated in, declared instead of inherited from the host
 * @param declaredJobs  how jobs declared in code are reconciled with the ones already in the database
 * @param settlement    the settlement job declared in code
 * @param shedlock      the ShedLock probe used for the side-by-side comparison
 * @param reminders     invoice reminders scheduled inside the business transaction
 */
@ConfigurationProperties("scheduling")
public record SchedulingProperties(String nodeId, ZoneId timeZone, DeclaredJobs declaredJobs, Settlement settlement,
        Shedlock shedlock, Reminders reminders) {

    public record DeclaredJobs(ReconcileMode mode) {
    }

    public record Settlement(String cron, int definitionVersion, int batchSize, long batchDelayMs) {
    }

    /** @param wakeAfterCommit signal the scheduler again once the transaction that stored the trigger commits */
    public record Reminders(boolean wakeAfterCommit) {
    }

    public record Shedlock(String cron, long durationMs, Duration lockAtMostFor, Duration lockAtLeastFor) {
    }

    public enum ReconcileMode {
        /** What spring.quartz.overwrite-existing-jobs=true does: every deploy resets runtime changes. */
        ALWAYS_OVERWRITE,
        /** What overwrite-existing-jobs=false does: a cron changed in code never reaches the database. */
        NEVER_OVERWRITE,
        /** Code overwrites the database only when the declared definitionVersion goes up. */
        VERSIONED
    }
}
