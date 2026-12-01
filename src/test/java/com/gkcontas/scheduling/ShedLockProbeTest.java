package com.gkcontas.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gkcontas.scheduling.shedlock.ShedLockProbe;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Test profile: the probe runs 2.5 s with lockAtMostFor 1 s. The lock is a lease, not
 * a mutex: once it expires, the next node's tick runs on top of the one still going.
 */
class ShedLockProbeTest extends IntegrationTestBase {

    @Autowired
    ShedLockProbe probe;

    @Test
    void lockAtMostForShorterThanTheJobLetsASecondNodeRunOnTopOfTheFirst() throws Exception {
        summaries.clear(ShedLockProbe.NAME);

        CompletableFuture<Void> first = CompletableFuture.runAsync(probe::run);
        Thread.sleep(300);
        probe.run(); // lock still held: skipped, returns at once
        assertThat(summary(ShedLockProbe.NAME).executions()).isEqualTo(1);

        Thread.sleep(1200);
        CompletableFuture<Void> second = CompletableFuture.runAsync(probe::run);
        CompletableFuture.allOf(first, second).get();

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(summary(ShedLockProbe.NAME).executions()).isEqualTo(2);
            assertThat(summary(ShedLockProbe.NAME).overlaps()).isEqualTo(1);
        });
    }
}
