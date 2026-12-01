package com.gkcontas.scheduling.probe;

import com.gkcontas.scheduling.execution.ExecutionRecorder;
import org.quartz.DisallowConcurrentExecution;

/**
 * Same work, but at most one execution per JobDetail in the whole cluster: the store
 * marks the job's other triggers BLOCKED in the database while one runs, on any node.
 */
@DisallowConcurrentExecution
public class SerialProbeJob extends ProbeJob {

    public SerialProbeJob(ExecutionRecorder recorder) {
        super(recorder);
    }
}
