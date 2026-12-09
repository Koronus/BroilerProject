package com.broiler_monitoring.blockchain;

import com.broiler_monitoring.entity.BatchEvent;
import java.time.Instant;
import java.util.UUID;

/** Public metadata only: private keys and signed transactions never leave the module. */
public record BlockchainRegistrationView(
        UUID eventId, String hashAlgorithm, String canonicalization, String eventHash,
        String mode, Long chainId, String contractAddress, String transactionHash,
        Long blockNumber, String blockHash, String registrationStatus, String verificationStatus,
        Instant verifiedAt, int attemptCount, Instant nextRetryAt, RegistrationError error) {
    public record RegistrationError(String code, String message, boolean retryable) {}

    public static BlockchainRegistrationView from(BatchEvent event, BlockchainOutbox job) {
        boolean modern = "1.0".equals(event.getSchemaVersion());
        return new BlockchainRegistrationView(event.getId(), modern ? EventHasher.ALGORITHM : null,
                modern ? EventHasher.CANONICALIZATION : null, event.getDataHash(), job == null ? (modern ? "UNCONFIGURED" : "MOCK") : job.getMode(),
                job == null ? null : job.getChainId(), job == null ? null : job.getContractAddress(), event.getBlockchainTxId(),
                job == null ? null : job.getBlockNumber(), job == null ? null : job.getBlockHash(),
                event.getBlockchainStatus(), event.getVerificationStatus(), event.getVerifiedAt(),
                job == null ? 0 : job.getAttemptCount(), job == null || !java.util.Set.of("QUEUED", "SUBMITTED").contains(event.getBlockchainStatus()) ? null : job.getNextAttemptAt(),
                event.getErrorCode() == null ? null : new RegistrationError(event.getErrorCode(), event.getErrorMessage(),
                        !event.getBlockchainStatus().equals("FAILED")
                                && java.util.Set.of("RPC_UNAVAILABLE", "RPC_ERROR", "AWAITING_CONFIRMATION").contains(event.getErrorCode())));
    }
}
