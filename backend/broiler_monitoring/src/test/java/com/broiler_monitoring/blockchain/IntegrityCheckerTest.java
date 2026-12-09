package com.broiler_monitoring.blockchain;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class IntegrityCheckerTest {
    private final UUID batch = UUID.randomUUID();
    private final String hash = "a".repeat(64);
    private ChainGateway.Observation observed(boolean exists, boolean successful, boolean canonical, long confirmations, String digest) {
        return new ChainGateway.Observation(new ChainGateway.Anchor(exists, batch, digest, 2),
                true, successful, canonical, confirmations, 2L, "0xblock");
    }
    @Test void requiresSuccessfulCanonicalReceiptAndEnoughConfirmations() {
        assertThat(IntegrityChecker.confirmed(batch, hash, observed(true, true, true, 1, hash), 2)).isFalse();
        assertThat(IntegrityChecker.confirmed(batch, hash, observed(true, true, true, 2, hash), 2)).isTrue();
        assertThatThrownBy(() -> IntegrityChecker.confirmed(batch, hash, observed(true, false, true, 2, hash), 2))
                .isInstanceOf(BlockchainException.class);
        assertThatThrownBy(() -> IntegrityChecker.confirmed(batch, hash, observed(true, true, false, 2, hash), 2))
                .isInstanceOf(BlockchainException.class);
    }
    @Test void detectsChangedDataEvenIfBothLocalHashesWereReplaced() {
        assertThatThrownBy(() -> IntegrityChecker.confirmed(batch, "b".repeat(64), observed(true, true, true, 2, hash), 1))
                .isInstanceOfSatisfying(BlockchainException.class, e -> assertThat(e.code()).isEqualTo("HASH_MISMATCH"));
    }
    @Test void missingReceiptNeverConfirmsAnAnchor() {
        assertThat(IntegrityChecker.confirmed(batch, hash,
                new ChainGateway.Observation(new ChainGateway.Anchor(true, batch, hash, 2), false, false, false, 0, null, null), 1)).isFalse();
    }
}
