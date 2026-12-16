package org.example.backend.stats.dto;

import java.util.List;
import java.util.ArrayList;
import java.util.Collections;

public class BehaviorBatchDTO {

    private List<BehaviorEventDTO> events;

    public List<BehaviorEventDTO> getEvents() { return events == null ? null : Collections.unmodifiableList(events); }
    public void setEvents(List<BehaviorEventDTO> events) { this.events = events == null ? null : new ArrayList<>(events); }
}
