package com.gkcontas.scheduling.invoice;

import com.gkcontas.scheduling.SchedulingProperties;
import java.sql.Timestamp;
import java.util.Date;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The invoice row and its reminder job are written in the same transaction. Spring's
 * job store takes its connection from the transaction in progress, so a rollback
 * removes both: no reminder for an invoice that does not exist, no invoice without one.
 *
 * <p>The price is timing. Quartz wakes its scheduler thread the moment the job is stored,
 * which is before the commit: the thread looks, sees nothing yet and goes back to sleep
 * for idleWaitTime (30 s). A reminder due in the next half minute would fire up to 30 s
 * late, so the service wakes the scheduler again once the transaction has committed.
 */
@Slf4j
@Service
public class InvoiceService {

    public static final String GROUP = "reminder";

    private final JdbcTemplate jdbc;
    private final Scheduler scheduler;
    private final TransactionTemplate newTransaction;
    private final boolean wakeAfterCommit;

    public InvoiceService(JdbcTemplate jdbc, Scheduler scheduler, PlatformTransactionManager transactionManager,
            SchedulingProperties properties) {
        this.jdbc = jdbc;
        this.scheduler = scheduler;
        this.wakeAfterCommit = properties.reminders().wakeAfterCommit();
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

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
        wakeSchedulerAfterCommit(trigger.getKey());
        return id;
    }

    /**
     * resumeTrigger on a trigger that is not paused changes nothing in the store but
     * signals the local scheduler thread, which then sees the committed trigger. It runs
     * in a transaction of its own: the committed one is still bound to the thread here.
     */
    private void wakeSchedulerAfterCommit(TriggerKey key) {
        if (!wakeAfterCommit || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    newTransaction.executeWithoutResult(status -> {
                        try {
                            scheduler.resumeTrigger(key);
                        } catch (SchedulerException e) {
                            throw new IllegalStateException(e);
                        }
                    });
                } catch (RuntimeException e) {
                    // the trigger is committed; at worst it fires on the next idle poll
                    log.warn("could not wake the scheduler for {}", key, e);
                }
            }
        });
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
