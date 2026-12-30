package com.agentforge.monitoring;

import java.util.List;

/** Unified monitoring feed response containing real persisted KPIs and items. */
public record MonitoringFeedResponse(
        Summary summary,
        List<MonitoringRecordDto> items) {

    public record Summary(
            int total,
            int running,
            int completed,
            int failed,
            long totalTokens) {
    }
}
