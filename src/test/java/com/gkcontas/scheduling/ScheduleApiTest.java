package com.gkcontas.scheduling;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class ScheduleApiTest extends IntegrationTestBase {

    private static final String CREATE = """
            {"name":"%s","cron":"%s","misfirePolicy":"DO_NOTHING","durationMs":100,"serial":true,"recoverable":true}
            """;

    private void create(String name, String cron) throws Exception {
        mvc.perform(post("/schedules").contentType(MediaType.APPLICATION_JSON).content(CREATE.formatted(name, cron)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.jobClass").value("SerialProbeJob"))
                .andExpect(jsonPath("$.misfirePolicy").value("DO_NOTHING"))
                .andExpect(jsonPath("$.timeZone").value("America/Sao_Paulo"))
                .andExpect(jsonPath("$.recoverable").value(true))
                .andExpect(jsonPath("$.data.durationMs").value("100"));
    }

    @Test
    void createRescheduleKeepingPolicyPauseResumeAndDelete() throws Exception {
        create("api-probe", "0 0/5 * * * ?");

        mvc.perform(put("/schedules/probe/api-probe/cron").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cron\":\"0 15 10 * * ?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cron").value("0 15 10 * * ?"))
                .andExpect(jsonPath("$.misfirePolicy").value("DO_NOTHING"));

        mvc.perform(post("/schedules/probe/api-probe/pause")).andExpect(jsonPath("$.state").value("PAUSED"));
        mvc.perform(post("/schedules/probe/api-probe/resume")).andExpect(jsonPath("$.state").value("NORMAL"));
        mvc.perform(get("/schedules")).andExpect(jsonPath("$[?(@.name == 'api-probe')]").exists());

        mvc.perform(delete("/schedules/probe/api-probe")).andExpect(status().isNoContent());
        mvc.perform(get("/schedules/probe/api-probe")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("schedule probe/api-probe not found"));
    }

    @Test
    void duplicateNameInvalidCronAndInvalidBodyAreRejected() throws Exception {
        create("api-dup", "0 0 * * * ?");
        mvc.perform(post("/schedules").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.formatted("api-dup", "0 0 * * * ?")))
                .andExpect(status().isConflict());

        mvc.perform(post("/schedules").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.formatted("api-bad-cron", "every minute")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("cron 'every minute' is not a valid Quartz cron expression"));

        mvc.perform(post("/schedules").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad Name\",\"cron\":\"\",\"durationMs\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[0]").value("cron: cron is required"))
                .andExpect(jsonPath("$.details[1]").value("durationMs: durationMs must not be negative"))
                .andExpect(jsonPath("$.details[2]").value("misfirePolicy: misfirePolicy is required"))
                .andExpect(jsonPath("$.details[3]")
                        .value("name: name must be 1 to 64 lowercase letters, digits or dashes"));
    }

    @Test
    void runNowFiresTheJobOnceWithoutTouchingTheTrigger() throws Exception {
        create("api-run", "0 0 0 1 1 ? 2099");
        scheduler.start();
        mvc.perform(post("/schedules/probe/api-run/run")).andExpect(status().isAccepted());

        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                .until(() -> summary("api-run").executions() == 1);
        mvc.perform(get("/executions/summary").param("job", "api-run"))
                .andExpect(jsonPath("$.executions").value(1))
                .andExpect(jsonPath("$.byNode.test-node").value(1));
    }
}
