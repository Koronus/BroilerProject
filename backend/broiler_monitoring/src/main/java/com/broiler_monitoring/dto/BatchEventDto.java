package com.broiler_monitoring.dto;

import com.broiler_monitoring.entity.BatchEvent;
import com.broiler_monitoring.blockchain.BlockchainRegistrationView;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record BatchEventDto(
        UUID id,
        UUID batchId,
        Integer sequence,
        String schemaVersion,
        String eventType,
        String eventTypeLabel,
        Instant occurredAt,
        Instant registeredAt,
        String description,
        Map<String, Object> payload,
        UUID actorId,
        String actorName,
        String dataHash,
        String blockchainTxId,
        String blockchainStatus,
        String verificationStatus,
        Instant verifiedAt,
        String errorCode,
        String errorMessage,
        BlockchainRegistrationView blockchain
) {
    public static BatchEventDto from(BatchEvent e) {
        return from(e, null);
    }

    public static BatchEventDto from(BatchEvent e, BlockchainRegistrationView blockchain) {
        return new BatchEventDto(
                e.getId(), e.getBatchId(), e.getSequence(), e.getSchemaVersion(),
                e.getEventType().name(),
                e.getEventType().getLabel(),
                e.getOccurredAt(), e.getRegisteredAt(), e.getDescription(), e.getPayload(),
                e.getActorId(), e.getActorName(),
                e.getDataHash(), e.getBlockchainTxId(), e.getBlockchainStatus(),
                e.getVerificationStatus(), e.getVerifiedAt(), e.getErrorCode(), e.getErrorMessage(), blockchain
        );
    }
}
