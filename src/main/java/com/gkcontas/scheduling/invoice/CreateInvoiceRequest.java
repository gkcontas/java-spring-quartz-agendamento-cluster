package com.gkcontas.scheduling.invoice;

import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;

public record CreateInvoiceRequest(
        @NotBlank(message = "customer is required")
        @Size(max = 120, message = "customer must be at most 120 characters")
        String customer,
        @NotNull(message = "amount is required")
        @Positive(message = "amount must be positive")
        BigDecimal amount,
        @NotNull(message = "remindAt is required")
        @Future(message = "remindAt must be in the future")
        Instant remindAt) {
}
