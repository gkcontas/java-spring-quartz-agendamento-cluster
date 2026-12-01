package com.gkcontas.scheduling.invoice;

import java.sql.Timestamp;
import java.util.Date;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The invoice row and its reminder job are written in the same transaction. Spring's
 * job store takes its connection from the transaction in progress, so a rollback
 * removes both: no reminder for an invoice that does not exist, no invoice without one.
 */
@Service
@RequiredArgsConstructor
public class InvoiceService {

    public static final String GROUP = "reminder";

    private final JdbcTemplate jdbc;
    private final Scheduler scheduler;

    @Transactional
    public long create(CreateInvoiceRequest request) throws SchedulerException {
        long id = jdbc.queryForObject("""
                insert into invoice (customer, amount, remind_at) values (?, ?, ?) returning id
                """, Long.class, request.customer(), request.amount(), Timestamp.from(request.remindAt()));
        JobDetail job = JobBuilder.newJob(InvoiceReminderJob.class)
                .withIdentity(jobName(id), GROUP)
                .usingJobData(InvoiceReminderJob.INVOICE_ID, String.valueOf(id))
                .requestRecovery(true)
                .build();
        Trigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(jobName(id), GROUP)
                .startAt(Date.from(request.remindAt()))
                // late is still useful for a reminder: fire as soon as a node is up
                .withSchedule(SimpleScheduleBuilder.simpleSchedule().withMisfireHandlingInstructionFireNow())
                .build();
        scheduler.scheduleJob(job, trigger);
        return id;
    }

    @Transactional(readOnly = true)
    public InvoiceView get(long id) throws SchedulerException {
        List<InvoiceView> found = jdbc.query("""
                select i.id, i.customer, i.amount, i.remind_at, r.sent_at, r.node
                from invoice i left join invoice_reminder r on r.invoice_id = i.id where i.id = ?
                """, (rs, n) -> new InvoiceView(rs.getLong(1), rs.getString(2), rs.getBigDecimal(3),
                rs.getTimestamp(4).toInstant(), false,
                rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(), rs.getString(6)), id);
        if (found.isEmpty()) {
            throw new InvoiceNotFoundException(id);
        }
        InvoiceView view = found.getFirst();
        boolean scheduled = scheduler.checkExists(JobKey.jobKey(jobName(id), GROUP));
        return new InvoiceView(view.id(), view.customer(), view.amount(), view.remindAt(), scheduled,
                view.reminderSentAt(), view.reminderSentBy());
    }

    public static String jobName(long invoiceId) {
        return "invoice-" + invoiceId;
    }
}
