package com.gkcontas.scheduling.probe;

import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.quartz.SchedulerException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/schedules")
@RequiredArgsConstructor
public class ScheduleController {

    private final ScheduleService schedules;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ScheduleView create(@Valid @RequestBody CreateScheduleRequest request) throws SchedulerException {
        return schedules.create(request);
    }

    @GetMapping
    public List<ScheduleView> list() throws SchedulerException {
        return schedules.list();
    }

    @GetMapping("/{group}/{name}")
    public ScheduleView get(@PathVariable String group, @PathVariable String name) throws SchedulerException {
        return schedules.get(group, name);
    }

    @PutMapping("/{group}/{name}/cron")
    public ScheduleView reschedule(@PathVariable String group, @PathVariable String name,
            @Valid @RequestBody UpdateCronRequest request) throws SchedulerException {
        return schedules.reschedule(group, name, request.cron());
    }

    @PostMapping("/{group}/{name}/pause")
    public ScheduleView pause(@PathVariable String group, @PathVariable String name) throws SchedulerException {
        return schedules.pause(group, name);
    }

    @PostMapping("/{group}/{name}/resume")
    public ScheduleView resume(@PathVariable String group, @PathVariable String name) throws SchedulerException {
        return schedules.resume(group, name);
    }

    @PostMapping("/{group}/{name}/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void run(@PathVariable String group, @PathVariable String name) throws SchedulerException {
        schedules.runNow(group, name);
    }

    @DeleteMapping("/{group}/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String group, @PathVariable String name) throws SchedulerException {
        schedules.delete(group, name);
    }
}
