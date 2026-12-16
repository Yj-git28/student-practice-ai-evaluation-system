package org.example.backend.analytics;

import java.util.List;

/**
 * 批量上报请求体。
 * 前端不是每点一下发一个请求，而是攒成一批（最多 20 条或 5 秒）再发，
 * 减少请求数，也顺手避开“页面关闭时最后几条丢失”的问题（pagehide 时立刻 flush）。
 */
public record BehaviorReportRequest(List<BehaviorEventDTO> events, String clientId) {
    public BehaviorReportRequest {
        events = events == null ? List.of() : List.copyOf(events);
    }
    @Override
    public List<BehaviorEventDTO> events() { return events; }
}
