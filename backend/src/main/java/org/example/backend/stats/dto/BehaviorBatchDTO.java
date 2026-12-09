package org.example.backend.stats.dto;

import java.util.List;

public class BehaviorBatchDTO {

    private List<BehaviorEventDTO> events;

    public List<BehaviorEventDTO> getEvents() { return events; }
    public void setEvents(List<BehaviorEventDTO> events) { this.events = events; }
}
