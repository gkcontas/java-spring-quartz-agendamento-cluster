package com.gkcontas.scheduling.probe;

import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.Trigger;

/**
 * What a cron trigger does with the firings it missed by more than the store's
 * misfireThreshold. Lateness below the threshold is not a misfire at all: those
 * firings simply run late, whatever the policy says.
 */
public enum MisfirePolicy {
    /** Run once now for everything missed, then follow the schedule (Quartz's smart policy for cron). */
    FIRE_ONCE_NOW,
    /** Drop everything missed and wait for the next scheduled time. */
    DO_NOTHING,
    /** Run every missed firing, back to back, as soon as possible. */
    IGNORE_MISFIRES;

    public CronScheduleBuilder apply(CronScheduleBuilder builder) {
        return switch (this) {
            case FIRE_ONCE_NOW -> builder.withMisfireHandlingInstructionFireAndProceed();
            case DO_NOTHING -> builder.withMisfireHandlingInstructionDoNothing();
            case IGNORE_MISFIRES -> builder.withMisfireHandlingInstructionIgnoreMisfires();
        };
    }

    public static MisfirePolicy of(int instruction) {
        return switch (instruction) {
            case CronTrigger.MISFIRE_INSTRUCTION_DO_NOTHING -> DO_NOTHING;
            case Trigger.MISFIRE_INSTRUCTION_IGNORE_MISFIRE_POLICY -> IGNORE_MISFIRES;
            default -> FIRE_ONCE_NOW;
        };
    }
}
