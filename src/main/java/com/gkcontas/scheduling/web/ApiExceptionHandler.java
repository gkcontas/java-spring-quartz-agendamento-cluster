package com.gkcontas.scheduling.web;

import com.gkcontas.scheduling.invoice.InvoiceNotFoundException;
import com.gkcontas.scheduling.probe.ScheduleConflictException;
import com.gkcontas.scheduling.probe.ScheduleNotFoundException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException e) {
        List<String> errors = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage()).sorted().toList();
        return body(HttpStatus.BAD_REQUEST, "validation failed", errors);
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, Object>> badRequest(Exception e) {
        String message = e instanceof HttpMessageNotReadableException ? "malformed request body" : e.getMessage();
        return body(HttpStatus.BAD_REQUEST, message, List.of());
    }

    @ExceptionHandler({ScheduleNotFoundException.class, InvoiceNotFoundException.class})
    ResponseEntity<Map<String, Object>> notFound(RuntimeException e) {
        return body(HttpStatus.NOT_FOUND, e.getMessage(), List.of());
    }

    @ExceptionHandler(ScheduleConflictException.class)
    ResponseEntity<Map<String, Object>> conflict(ScheduleConflictException e) {
        return body(HttpStatus.CONFLICT, e.getMessage(), List.of());
    }

    private static ResponseEntity<Map<String, Object>> body(HttpStatus status, String message, List<String> errors) {
        return ResponseEntity.status(status).body(Map.of("status", status.value(), "error", message, "details", errors));
    }
}
