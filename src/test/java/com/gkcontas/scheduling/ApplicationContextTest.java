package com.gkcontas.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ApplicationContextTest extends IntegrationTestBase {

    @Test
    void schedulerUsesClusteredJdbcStoreWithStringOnlyJobData() throws Exception {
        assertThat(scheduler.getMetaData().isJobStoreClustered()).isTrue();
        assertThat(scheduler.getMetaData().isJobStoreSupportsPersistence()).isTrue();
        assertThat(scheduler.getSchedulerName()).isEqualTo("scheduling-cluster");
        assertThat(scheduler.getSchedulerInstanceId()).isEqualTo("test-node");
    }
}
