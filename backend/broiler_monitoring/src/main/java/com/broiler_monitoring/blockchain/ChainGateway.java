package com.broiler_monitoring.blockchain;

import java.math.BigInteger;
import java.util.UUID;

public interface ChainGateway {
    record Signed(String raw, String hash, BigInteger nonce) {}
    record Anchor(boolean exists, UUID batchId, String eventHash, long blockNumber) {}
    record Observation(Anchor anchor, boolean receiptPresent, boolean successful, boolean canonical,
                       long confirmations, Long blockNumber, String blockHash) {}

    void validateNetwork(BlockchainOutbox job);
    BigInteger pendingNonce();
    Signed sign(UUID batchId, UUID eventId, String eventHash, BigInteger nonce);
    void broadcast(Signed signed);
    Observation observe(BlockchainOutbox job, UUID eventId);
}
