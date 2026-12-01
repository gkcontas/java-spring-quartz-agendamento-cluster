package com.gkcontas.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gkcontas.scheduling.invoice.CreateInvoiceRequest;
import com.gkcontas.scheduling.invoice.InvoiceService;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.quartz.JobKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;

class InvoiceReminderTest extends IntegrationTestBase {

    @Autowired
    InvoiceService invoices;

    @Autowired
    TransactionTemplate tx;

    @Test
    void rollbackOfTheBusinessTransactionAlsoRemovesTheScheduledReminder() {
        AtomicLong id = new AtomicLong();
        tx.executeWithoutResult(status -> {
            try {
                id.set(invoices.create(new CreateInvoiceRequest("acme", new BigDecimal("10.00"),
                        Instant.now().plusSeconds(3600))));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            status.setRollbackOnly(); // something after the scheduling failed
        });

        assertThat(jdbc.queryForObject("select count(*) from invoice where id = ?", Integer.class, id.get())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from qrtz_job_details where job_name = ?", Integer.class,
                InvoiceService.jobName(id.get()))).isZero();
    }

    @Test
    void reminderFiresAtItsTimeOnceAndCarriesTheInvoiceIdAsAStringParameter() throws Exception {
        scheduler.start();
        String body = mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
                        {"customer":"acme","amount":125.50,"remindAt":"%s"}
                        """.formatted(Instant.now().plusSeconds(2))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reminderScheduled").value(true))
                .andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(body.replaceAll(".*\"id\":(\\d+).*", "$1"));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                mvc.perform(get("/invoices/" + id)).andExpect(jsonPath("$.reminderSentBy").value("test-node")));
        // one-shot trigger: once fired, the non-durable job is removed from the store
        assertThat(scheduler.checkExists(JobKey.jobKey(InvoiceService.jobName(id), InvoiceService.GROUP))).isFalse();
    }

    @Test
    void invalidInvoiceIsRejectedWithExplicitEnglishMessages() throws Exception {
        mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
                        {"customer":"","amount":-1,"remindAt":"2020-01-01T00:00:00Z"}
                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[0]").value("amount: amount must be positive"))
                .andExpect(jsonPath("$.details[1]").value("customer: customer is required"))
                .andExpect(jsonPath("$.details[2]").value("remindAt: remindAt must be in the future"));
        mvc.perform(get("/invoices/999999")).andExpect(status().isNotFound());
    }

    /**
     * The job store locks QRTZ_LOCKS 'TRIGGER_ACCESS' when inserting a job (lockOnInsert),
     * and inside a business transaction that row lock lasts until the commit. Every node
     * needs the same lock to fire anything, so a slow transaction stalls the cluster.
     */
    @Test
    void slowTransactionThatSchedulesAJobHoldsTheClusterWideTriggerLockUntilItCommits() throws Exception {
        scheduler.start();
        scheduler.scheduleJob(org.quartz.JobBuilder.newJob(com.gkcontas.scheduling.probe.ProbeJob.class)
                        .withIdentity("heartbeat", "probe").build(),
                org.quartz.TriggerBuilder.newTrigger().withIdentity("heartbeat", "probe")
                        .withSchedule(org.quartz.CronScheduleBuilder.cronSchedule("* * * * * ?")).build());
        await().atMost(Duration.ofSeconds(10)).until(() -> summary("heartbeat").executions() >= 2);

        tx.executeWithoutResult(status -> {
            try {
                invoices.create(new CreateInvoiceRequest("slow", BigDecimal.TEN, Instant.now().plusSeconds(3600)));
                Thread.sleep(3000);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        await().atMost(Duration.ofSeconds(10)).until(() -> summary("heartbeat").executions() >= 7);

        assertThat(summary("heartbeat").latenessMaxMs()).isGreaterThan(2000);
    }
}
