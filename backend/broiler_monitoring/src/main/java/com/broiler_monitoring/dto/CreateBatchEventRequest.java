package com.broiler_monitoring.dto;

import com.broiler_monitoring.enumerated.BatchEventType;
import java.time.Instant;
import java.util.Map;

public record CreateBatchEventRequest(
        BatchEventType eventType,
        Instant occurredAt,
        String description,
        Map<String, Object> payload
) {}
