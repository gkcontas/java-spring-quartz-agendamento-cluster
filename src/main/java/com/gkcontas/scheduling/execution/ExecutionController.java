package com.gkcontas.scheduling.execution;

import java.time.Duration;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/executions")
@RequiredArgsConstructor
public class ExecutionController {

    private final ExecutionSummaryService summaries;

    @GetMapping("/summary")
    public ExecutionSummary summary(@RequestParam String job,
            @RequestParam(required = false) Integer periodSeconds) {
        return summaries.summarize(job, periodSeconds == null ? null : Duration.ofSeconds(periodSeconds));
    }

    @DeleteMapping
    public Map<String, Integer> clear(@RequestParam(required = false) String job) {
        return Map.of("deleted", summaries.clear(job));
    }
}
