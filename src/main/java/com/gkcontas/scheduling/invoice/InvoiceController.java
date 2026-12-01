package com.gkcontas.scheduling.invoice;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.quartz.SchedulerException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/invoices")
@RequiredArgsConstructor
public class InvoiceController {

    private final InvoiceService invoices;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public InvoiceView create(@Valid @RequestBody CreateInvoiceRequest request) throws SchedulerException {
        return invoices.get(invoices.create(request));
    }

    @GetMapping("/{id}")
    public InvoiceView get(@PathVariable long id) throws SchedulerException {
        return invoices.get(id);
    }
}
