package com.gkcontas.scheduling.shedlock;

import com.gkcontas.scheduling.SchedulingProperties;
import com.gkcontas.scheduling.execution.Engine;
import com.gkcontas.scheduling.execution.ExecutionRecorder;
import com.gkcontas.scheduling.execution.Outcome;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The same probe as the Quartz one, on the project 10 model: every node has its own
 * timer and the lock only decides who runs a given tick. Nothing remembers the schedule,
 * so a tick nobody was alive for, or one whose runner died, is simply gone.
 */
@Component
@RequiredArgsConstructor
public class ShedLockProbe {

    public static final String NAME = "shedlock-probe";

    private final ExecutionRecorder recorder;
    private final SchedulingProperties properties;

    @Scheduled(cron = "${scheduling.shedlock.cron}", zone = "${scheduling.time-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "${scheduling.shedlock.lock-at-most-for}",
            lockAtLeastFor = "${scheduling.shedlock.lock-at-least-for}")
    public void run() {
        // @Scheduled does not expose the planned time; ticks are on whole seconds, so the
        // start truncated to the second is the tick being executed
        Instant scheduledAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        long id = recorder.start(Engine.SHEDLOCK, NAME, properties.nodeId(), scheduledAt, false);
        try {
            Thread.sleep(properties.shedlock().durationMs());
            recorder.finish(id, Outcome.SUCCEEDED);
        } catch (InterruptedException e) {
            recorder.finish(id, Outcome.INTERRUPTED);
            Thread.currentThread().interrupt();
        }
    }
}
