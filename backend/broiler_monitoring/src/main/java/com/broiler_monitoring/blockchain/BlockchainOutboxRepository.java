package com.broiler_monitoring.blockchain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigInteger;
import java.util.List;
import java.util.UUID;

public interface BlockchainOutboxRepository extends JpaRepository<BlockchainOutbox, UUID> {
    @Query(value = """
            SELECT o.event_id FROM blockchain_outbox o JOIN batch_events e ON e.id = o.event_id
            WHERE e.blockchain_status IN ('QUEUED', 'SUBMITTED') AND o.next_attempt_at <= :now
            ORDER BY o.next_attempt_at, e.registered_at LIMIT 1
            """, nativeQuery = true)
    List<UUID> findDue(java.time.Instant now);

    // This module uses one signing account per chain, across all contract deployments.
    @Query("select max(o.nonce) from BlockchainOutbox o where o.chainId = :chainId")
    BigInteger highestReservedNonce(long chainId);
}
