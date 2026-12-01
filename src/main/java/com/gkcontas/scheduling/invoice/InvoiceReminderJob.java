package com.gkcontas.scheduling.invoice;

import java.sql.Timestamp;
import java.time.Instant;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.SchedulerException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * One-shot reminder for one invoice. Its only parameter is the invoice id, kept as a
 * String in the JobDataMap: the store runs with useProperties=true and refuses anything
 * else, so no serialized Java object is ever written to the database.
 */
public class InvoiceReminderJob implements Job {

    public static final String INVOICE_ID = "invoiceId";

    private final JdbcTemplate jdbc;

    public InvoiceReminderJob(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        long invoiceId = Long.parseLong(context.getMergedJobDataMap().getString(INVOICE_ID));
        try {
            // recoverable, so it may run twice: the primary key makes the second one a no-op
            jdbc.update("""
                    insert into invoice_reminder (invoice_id, node, sent_at) values (?, ?, ?)
                    on conflict (invoice_id) do nothing
                    """, invoiceId, context.getScheduler().getSchedulerInstanceId(), Timestamp.from(Instant.now()));
        } catch (SchedulerException e) {
            throw new JobExecutionException(e);
        }
    }
}
