package com.broiler_monitoring.blockchain;

import com.broiler_monitoring.enumerated.BatchEventType;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

class EventPayloadValidatorTest {
    private final EventPayloadValidator validator = new EventPayloadValidator();

    @Test void acceptsTypedWeighing() {
        assertThat(validator.normalize(BatchEventType.WEIGHING, Map.of("sampleSize", 100, "averageWeightGrams", 1850)))
                .containsKeys("sampleSize", "averageWeightGrams");
    }

    @Test void rejectsUnknownFieldsAndFloatingPointCounters() {
        assertThatThrownBy(() -> validator.normalize(BatchEventType.WEIGHING,
                Map.of("sampleSize", 100, "averageWeightGrams", 1850, "hidden", "value"))).isInstanceOf(BlockchainException.class);
        assertThatThrownBy(() -> validator.normalize(BatchEventType.WEIGHING,
                Map.of("sampleSize", 100.0, "averageWeightGrams", 1850))).isInstanceOf(BlockchainException.class);
    }

    @Test void rejectsUnsafeIntegersAndNegativeValues() {
        assertThatThrownBy(() -> validator.normalize(BatchEventType.WEIGHING,
                Map.of("sampleSize", 9007199254740992L, "averageWeightGrams", 1850))).isInstanceOf(BlockchainException.class);
        assertThatThrownBy(() -> validator.normalize(BatchEventType.WEIGHING,
                Map.of("sampleSize", -1, "averageWeightGrams", 1850))).isInstanceOf(BlockchainException.class);
    }

    @Test void normalizesOptionalFieldsToExplicitNull() {
        var result = validator.normalize(BatchEventType.MORTALITY_RECORDED, Map.of("deadBirdCount", 2, "currentBirdCountAfter", 998));
        assertThat(result).containsEntry("reason", null);
    }

    @Test void validatesDecimalDoseWithoutImplicitRounding() {
        assertThat(validator.normalize(BatchEventType.VACCINATION, Map.of("vaccineName", "V", "vaccinatedBirdCount", 100,
                "dose", "0.5", "doseUnit", "ml"))).containsEntry("dose", "0.5");
        assertThatThrownBy(() -> validator.normalize(BatchEventType.VACCINATION, Map.of("vaccineName", "V", "vaccinatedBirdCount", 100,
                "dose", "0.50", "doseUnit", "ml"))).isInstanceOf(BlockchainException.class);
    }

    @Test void rawRequestRejectsDuplicateUnknownKeysAndLocalTimestamps() {
        assertThatThrownBy(() -> validator.parseRequest("{\"eventType\":\"WEIGHING\",\"eventType\":\"SHIPMENT\",\"payload\":{}}"))
                .isInstanceOf(BlockchainException.class);
        assertThatThrownBy(() -> validator.parseRequest("{\"eventType\":\"WEIGHING\",\"actorId\":\"spoofed\",\"payload\":{}}"))
                .isInstanceOf(BlockchainException.class);
        assertThatThrownBy(() -> validator.parseRequest("{\"eventType\":\"WEIGHING\",\"occurredAt\":\"2026-11-09T10:00:00\",\"payload\":{}}"))
                .isInstanceOf(BlockchainException.class);
    }
}
