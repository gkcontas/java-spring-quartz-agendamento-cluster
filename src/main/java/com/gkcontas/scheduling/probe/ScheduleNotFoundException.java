package com.gkcontas.scheduling.probe;

public class ScheduleNotFoundException extends RuntimeException {

    public ScheduleNotFoundException(String group, String name) {
        super("schedule " + group + "/" + name + " not found");
    }
}
