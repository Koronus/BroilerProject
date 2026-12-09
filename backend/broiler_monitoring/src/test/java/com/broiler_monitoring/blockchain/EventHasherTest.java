package com.broiler_monitoring.blockchain;

import com.broiler_monitoring.entity.BatchEvent;
import com.broiler_monitoring.enumerated.BatchEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class EventHasherTest {
    private final EventHasher hasher = new EventHasher();

    static BatchEvent event() {
        BatchEvent e = new BatchEvent();
        e.setId(UUID.fromString("5ce4cc87-608f-44df-876b-b313a1bb66c7"));
        e.setBatchId(UUID.fromString("91588ab9-f9ad-480c-8186-b665ac178f3b"));
        e.setSequence(3); e.setEventType(BatchEventType.WEIGHING);
        e.setOccurredAt(Instant.parse("2026-11-09T07:00:00Z"));
        e.setRegisteredAt(Instant.parse("2026-11-09T07:05:00Z"));
        e.setDescription("Контрольное взвешивание 100 голов");
        e.setActorId(UUID.fromString("e1af007c-e03d-4ccd-9b72-bfc4e09f5ef8")); e.setActorName("Иван Петров");
        e.setPayload(new LinkedHashMap<>(Map.of("sampleSize", 100, "averageWeightGrams", 1850)));
        return e;
    }

    @Test void canonicalizationIgnoresObjectKeyOrderAndWhitespaceButPreservesArrays() {
        assertThat(hasher.canonicalize(" {\"b\":{\"z\":1,\"a\":2},\"a\":[3,2,1]} "))
                .isEqualTo("{\"a\":[3,2,1],\"b\":{\"a\":2,\"z\":1}}");
    }

    @Test void usesRfc8785NumberSerializationRatherThanJacksonSorting() {
        assertThat(hasher.canonicalize("{\"values\":[1.0,-0,1e30,0.000001,0.0000001]}"))
                .isEqualTo("{\"values\":[1,0,1e+30,0.000001,1e-7]}");
    }

    @Test void rejectsDuplicateKeys() {
        assertThatThrownBy(() -> hasher.canonicalize("{\"payload\":{\"x\":1,\"x\":2}}"))
                .isInstanceOf(BlockchainException.class);
    }

    @Test void knownSha256Vector() {
        assertThat(hasher.sha256("abc")).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test void eventMatchesIndependentContractFixture() throws Exception {
        try (var json = getClass().getResourceAsStream("/blockchain/weighing-event-v1.json");
             var digest = getClass().getResourceAsStream("/blockchain/weighing-event-v1.sha256")) {
            String fixture = new String(json.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(hasher.canonicalize(event())).isEqualTo(hasher.canonicalize(fixture));
            assertThat(hasher.hash(event())).isEqualTo(new String(digest.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"payload", "description", "actor", "registeredAt", "occurredAt", "sequence", "batchId", "eventId", "eventType"})
    void everyPersistedBusinessFieldIsProtected(String field) {
        BatchEvent e = event(); String before = hasher.hash(e);
        switch (field) {
            case "payload" -> e.getPayload().put("averageWeightGrams", 1851);
            case "description" -> e.setDescription("Изменено");
            case "actor" -> e.setActorName("Другой сотрудник");
            case "registeredAt" -> e.setRegisteredAt(e.getRegisteredAt().plusMillis(1));
            case "occurredAt" -> e.setOccurredAt(e.getOccurredAt().plusMillis(1));
            case "sequence" -> e.setSequence(4);
            case "batchId" -> e.setBatchId(UUID.randomUUID());
            case "eventId" -> e.setId(UUID.randomUUID());
            case "eventType" -> e.setEventType(BatchEventType.BATCH_UPDATED);
        }
        assertThat(hasher.hash(e)).isNotEqualTo(before);
    }

    @Test void technicalMetadataDoesNotChangeTheHash() {
        BatchEvent e = event(); String before = hasher.hash(e);
        e.setBlockchainStatus("CONFIRMED"); e.setBlockchainTxId("0x123"); e.setDataHash("changed");
        e.setVerificationStatus("MATCH"); e.setVerifiedAt(Instant.now()); e.setErrorMessage("error");
        assertThat(hasher.hash(e)).isEqualTo(before);
    }

    @Test void rejectsLegacySchemaAndSubMillisecondPrecision() {
        BatchEvent e = event(); e.setSchemaVersion("legacy-0");
        assertThatThrownBy(() -> hasher.hash(e)).isInstanceOf(BlockchainException.class);
        e.setSchemaVersion("1.0"); e.setOccurredAt(e.getOccurredAt().plusNanos(1));
        assertThatThrownBy(() -> hasher.hash(e)).isInstanceOf(BlockchainException.class);
    }
}
