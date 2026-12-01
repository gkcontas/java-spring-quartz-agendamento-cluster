package com.gkcontas.scheduling;

import com.gkcontas.scheduling.execution.ExecutionSummary;
import com.gkcontas.scheduling.execution.ExecutionSummaryService;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Singleton container, started once per JVM in a static initializer. Never
 * {@code @Testcontainers}: cached Spring contexts would outlive a per-class container.
 *
 * <p>The scheduler is in standby unless a test starts it, and every test uses job names
 * of its own, so executions still finishing after a test do not leak into the next.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class IntegrationTestBase {

    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("scheduling")
                    .withUsername("scheduling")
                    .withPassword("scheduling");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    protected Scheduler scheduler;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected ExecutionSummaryService summaries;

    @AfterEach
    void standbyAndClear() throws SchedulerException {
        scheduler.standby();
        scheduler.clear();
    }

    protected ExecutionSummary summary(String job) {
        return summaries.summarize(job, null);
    }

    protected ExecutionSummary summary(String job, Duration period) {
        return summaries.summarize(job, period);
    }
}
