package com.broiler_monitoring.blockchain;

import com.broiler_monitoring.entity.BatchEvent;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.erdtman.jcs.JsonCanonicalizer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** Hashes the persisted business fields only; transaction metadata is deliberately excluded. */
@Component
public class EventHasher {
    public static final String ALGORITHM = "SHA-256";
    public static final String CANONICALIZATION = "JCS-RFC8785";
    private static final DateTimeFormatter UTC_MILLIS = new DateTimeFormatterBuilder().appendInstant(3).toFormatter();
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    public String canonicalize(String input) {
        try {
            json.readTree(input); // Also rejects duplicate keys, before JCS can lose them.
            return new JsonCanonicalizer(input).getEncodedString();
        } catch (Exception e) {
            throw new BlockchainException("INVALID_EVENT", "Некорректный JSON события", false);
        }
    }

    public String canonicalize(BatchEvent event) {
        if (!"1.0".equals(event.getSchemaVersion()))
            throw new BlockchainException("UNSUPPORTED_SCHEMA_VERSION", "Версия события не поддерживается", false);
        if (event.getId() == null || event.getBatchId() == null || event.getSequence() == null
                || event.getSequence() < 1 || event.getEventType() == null || event.getOccurredAt() == null
                || event.getRegisteredAt() == null || event.getPayload() == null || event.getDescription() == null)
            throw new BlockchainException("INVALID_EVENT", "Не заполнены обязательные поля события", false);
        if (event.getOccurredAt().getNano() % 1_000_000 != 0 || event.getRegisteredAt().getNano() % 1_000_000 != 0)
            throw new BlockchainException("INVALID_EVENT", "Время события должно иметь точность миллисекунд", false);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("schemaVersion", event.getSchemaVersion());
        fields.put("eventId", event.getId().toString());
        fields.put("batchId", event.getBatchId().toString());
        fields.put("sequence", event.getSequence());
        fields.put("eventType", event.getEventType().name());
        fields.put("occurredAt", UTC_MILLIS.format(event.getOccurredAt()));
        fields.put("registeredAt", UTC_MILLIS.format(event.getRegisteredAt()));
        Map<String, Object> actor = new LinkedHashMap<>();
        actor.put("id", event.getActorId() == null ? null : event.getActorId().toString());
        actor.put("name", event.getActorName());
        fields.put("actor", event.getActorId() == null && event.getActorName() == null ? null : actor);
        fields.put("description", event.getDescription());
        fields.put("payload", event.getPayload());
        return canonicalize(write(fields));
    }

    public String hash(BatchEvent event) { return sha256(canonicalize(event)); }

    public String sha256(String canonicalJson) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(ALGORITHM)
                    .digest(canonicalJson.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", e);
        }
    }

    public JsonNode tree(Object value) { return json.valueToTree(value); }

    public String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new BlockchainException("INVALID_EVENT", "Данные события не сериализуются", false); }
    }
}
