package com.gkcontas.scheduling.probe;

import jakarta.validation.constraints.NotBlank;

public record UpdateCronRequest(@NotBlank(message = "cron is required") String cron) {
}
