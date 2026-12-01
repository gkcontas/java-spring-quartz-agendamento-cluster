package com.gkcontas.scheduling.probe;

import java.time.Instant;
import java.util.Map;

public record ScheduleView(String group, String name, String jobClass, String cron, String timeZone,
        String misfirePolicy, String state, Instant nextFireTime, Instant previousFireTime, boolean serial,
        boolean recoverable, Map<String, String> data) {
}
