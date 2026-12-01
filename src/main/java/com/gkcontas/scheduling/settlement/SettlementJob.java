package com.gkcontas.scheduling.settlement;

import com.gkcontas.scheduling.SchedulingProperties;
import com.gkcontas.scheduling.execution.Engine;
import com.gkcontas.scheduling.execution.ExecutionRecorder;
import com.gkcontas.scheduling.execution.Outcome;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.SchedulerException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Settles pending payments in committed batches.
 *
 * <p>The job requests recovery, so a node dying mid-run makes another node run it again:
 * delivery is at-least-once. It stays correct because the unit of work is the batch,
 * not the run: each batch claims only rows still PENDING ({@code FOR UPDATE SKIP LOCKED})
 * and commits, so the recovered run picks up exactly what the dead one left behind.
 */
@DisallowConcurrentExecution
public class SettlementJob implements Job {

    public static final String NAME = "settlement";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SchedulingProperties properties;
    private final ExecutionRecorder recorder;

    public SettlementJob(JdbcTemplate jdbc, TransactionTemplate tx, SchedulingProperties properties,
            ExecutionRecorder recorder) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.properties = properties;
        this.recorder = recorder;
    }

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        String node;
        try {
            node = context.getScheduler().getSchedulerInstanceId();
        } catch (SchedulerException e) {
            throw new JobExecutionException(e);
        }
        long id = recorder.start(Engine.QUARTZ, NAME, node, context.getScheduledFireTime().toInstant(),
                context.isRecovering());
        SchedulingProperties.Settlement settings = properties.settlement();
        try {
            while (settleBatch(node, settings.batchSize()) > 0) {
                Thread.sleep(settings.batchDelayMs());
            }
            recorder.finish(id, Outcome.SUCCEEDED);
        } catch (InterruptedException e) {
            recorder.finish(id, Outcome.INTERRUPTED);
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            recorder.finish(id, Outcome.FAILED);
            throw new JobExecutionException(e);
        }
    }

    int settleBatch(String node, int batchSize) {
        Integer settled = tx.execute(status -> jdbc.update("""
                update payment
                set status = 'SETTLED', settled_at = clock_timestamp(), settled_by = ?, settle_count = settle_count + 1
                where id in (select id from payment where status = 'PENDING'
                             order by id limit ? for update skip locked)
                """, node, batchSize));
        return settled == null ? 0 : settled;
    }
}
