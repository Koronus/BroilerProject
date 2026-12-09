package com.broiler_monitoring.blockchain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigInteger;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "blockchain_outbox")
@Getter
@Setter
@NoArgsConstructor
public class BlockchainOutbox {
    @Id private UUID eventId;
    @Column(nullable = false, length = 64) private String eventHash;
    @Column(nullable = false) private String mode;
    @Column(nullable = false) private long chainId;
    @Column(nullable = false) private String contractAddress;
    @Column(columnDefinition = "text") private String signedTransaction;
    @Column(precision = 78, scale = 0) private BigInteger nonce;
    private String transactionHash;
    private Long blockNumber;
    private String blockHash;
    @Column(nullable = false) private int attemptCount;
    @Column(nullable = false) private Instant nextAttemptAt;
    private Instant submittedAt;
    @Version private long version;
}
