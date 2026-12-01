package com.gkcontas.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.quartz.Scheduler;
import org.springframework.beans.factory.annotation.Autowired;

class ApplicationContextTest extends IntegrationTestBase {

    @Autowired
    Scheduler scheduler;

    @Test
    void schedulerUsesClusteredJdbcStore() throws Exception {
        assertThat(scheduler.getMetaData().isJobStoreClustered()).isTrue();
        assertThat(scheduler.getMetaData().isJobStoreSupportsPersistence()).isTrue();
    }
}
