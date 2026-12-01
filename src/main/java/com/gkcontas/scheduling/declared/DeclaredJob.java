package com.gkcontas.scheduling.declared;

import com.gkcontas.scheduling.probe.MisfirePolicy;
import org.quartz.Job;

/**
 * A job whose definition lives in code. {@code version} is bumped by whoever changes the
 * definition on purpose; that is the only signal that the database copy is out of date.
 */
public record DeclaredJob(String name, Class<? extends Job> jobClass, String cron, int version, boolean recoverable,
        MisfirePolicy misfirePolicy) {
}
