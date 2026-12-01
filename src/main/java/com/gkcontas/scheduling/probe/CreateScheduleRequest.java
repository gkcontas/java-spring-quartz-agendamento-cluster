package com.gkcontas.scheduling.probe;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record CreateScheduleRequest(
        @NotBlank(message = "name is required")
        @Pattern(regexp = "[a-z0-9-]{1,64}", message = "name must be 1 to 64 lowercase letters, digits or dashes")
        String name,
        @NotBlank(message = "cron is required")
        String cron,
        @NotNull(message = "misfirePolicy is required")
        MisfirePolicy misfirePolicy,
        @Min(value = 0, message = "durationMs must not be negative")
        @Max(value = 600_000, message = "durationMs must be at most 600000")
        long durationMs,
        boolean serial,
        boolean recoverable) {
}
