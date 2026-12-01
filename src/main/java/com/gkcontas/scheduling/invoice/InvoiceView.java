package com.gkcontas.scheduling.invoice;

import java.math.BigDecimal;
import java.time.Instant;

public record InvoiceView(long id, String customer, BigDecimal amount, Instant remindAt, boolean reminderScheduled,
        Instant reminderSentAt, String reminderSentBy) {
}
