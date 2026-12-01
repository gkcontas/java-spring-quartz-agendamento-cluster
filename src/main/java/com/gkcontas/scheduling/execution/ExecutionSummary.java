package com.gkcontas.scheduling.execution;

import java.util.Map;

/**
 * @param duplicateRuns      executions beyond the first for the same scheduled time (includes recoveries)
 * @param recoveredRuns      executions Quartz started as a recovery of a dead node's job
 * @param unfinished         executions that started and never finished (still running, or the node died)
 * @param overlaps           finished executions that started before the previous one finished
 * @param missedTicks        gaps between consecutive scheduled times, in periods, when a period is given
 */
public record ExecutionSummary(String job, int executions, int distinctScheduledTimes, int duplicateRuns,
        int recoveredRuns, int unfinished, int overlaps, Integer missedTicks, Map<String, Integer> byNode,
        Long latenessP50Ms, Long latenessP99Ms, Long latenessMaxMs) {
}
