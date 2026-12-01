package com.gkcontas.scheduling;

import static com.gkcontas.scheduling.SchedulingProperties.ReconcileMode.ALWAYS_OVERWRITE;
import static com.gkcontas.scheduling.SchedulingProperties.ReconcileMode.NEVER_OVERWRITE;
import static com.gkcontas.scheduling.SchedulingProperties.ReconcileMode.VERSIONED;
import static org.assertj.core.api.Assertions.assertThat;

import com.gkcontas.scheduling.declared.DeclaredJob;
import com.gkcontas.scheduling.declared.DeclaredJobsReconciler;
import com.gkcontas.scheduling.declared.DeclaredJobsReconciler.Result;
import com.gkcontas.scheduling.probe.MisfirePolicy;
import com.gkcontas.scheduling.probe.ProbeJob;
import com.gkcontas.scheduling.probe.ScheduleService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** One deploy history, replayed against each reconcile mode. */
class DeclaredJobsReconcilerTest extends IntegrationTestBase {

    private static final String CODE_CRON = "0 0 2 * * ?";
    private static final String OPERATOR_CRON = "0 30 4 * * ?";
    private static final String FIXED_CRON = "0 0 3 * * ?";

    @Autowired
    DeclaredJobsReconciler reconciler;

    @Autowired
    ScheduleService schedules;

    private Result deploy(String cron, int version, SchedulingProperties.ReconcileMode mode) throws Exception {
        return reconciler.reconcile(List.of(new DeclaredJob("nightly", ProbeJob.class, cron, version, true,
                MisfirePolicy.FIRE_ONCE_NOW)), mode).get("nightly");
    }

    private String storedCron() throws Exception {
        return schedules.get(DeclaredJobsReconciler.GROUP, "nightly").cron();
    }

    private void operatorReschedules() throws Exception {
        schedules.reschedule(DeclaredJobsReconciler.GROUP, "nightly", OPERATOR_CRON);
    }

    @Test
    void alwaysOverwriteUndoesTheOperatorsRescheduleOnEveryDeploy() throws Exception {
        assertThat(deploy(CODE_CRON, 1, ALWAYS_OVERWRITE)).isEqualTo(Result.CREATED);
        operatorReschedules();

        assertThat(deploy(CODE_CRON, 1, ALWAYS_OVERWRITE)).isEqualTo(Result.UPDATED);
        assertThat(storedCron()).isEqualTo(CODE_CRON);
    }

    @Test
    void neverOverwriteKeepsTheRescheduleButAlsoIgnoresAFixShippedInCode() throws Exception {
        deploy(CODE_CRON, 1, NEVER_OVERWRITE);
        operatorReschedules();

        assertThat(deploy(FIXED_CRON, 2, NEVER_OVERWRITE)).isEqualTo(Result.KEPT);
        assertThat(storedCron()).isEqualTo(OPERATOR_CRON);
    }

    @Test
    void versionedKeepsRuntimeChangesUntilTheCodeDeclaresANewVersion() throws Exception {
        deploy(CODE_CRON, 1, VERSIONED);
        operatorReschedules();

        assertThat(deploy(CODE_CRON, 1, VERSIONED)).isEqualTo(Result.KEPT);
        assertThat(storedCron()).isEqualTo(OPERATOR_CRON);

        // changing the cron without bumping the version is not a new definition
        assertThat(deploy(FIXED_CRON, 1, VERSIONED)).isEqualTo(Result.KEPT);
        assertThat(storedCron()).isEqualTo(OPERATOR_CRON);

        assertThat(deploy(FIXED_CRON, 2, VERSIONED)).isEqualTo(Result.UPDATED);
        assertThat(storedCron()).isEqualTo(FIXED_CRON);

        // a node still on the previous release starting during a rolling deploy
        assertThat(deploy(CODE_CRON, 1, VERSIONED)).isEqualTo(Result.KEPT_NEWER_IN_DATABASE);
        assertThat(storedCron()).isEqualTo(FIXED_CRON);
    }

    @Test
    void reschedulingKeepsTheMisfirePolicyAndTheJobData() throws Exception {
        deploy(CODE_CRON, 3, VERSIONED);
        operatorReschedules();

        var view = schedules.get(DeclaredJobsReconciler.GROUP, "nightly");
        assertThat(view.misfirePolicy()).isEqualTo("FIRE_ONCE_NOW");
        assertThat(view.data()).containsEntry(DeclaredJobsReconciler.VERSION, "3");
        assertThat(view.timeZone()).isEqualTo("America/Sao_Paulo");
    }
}
