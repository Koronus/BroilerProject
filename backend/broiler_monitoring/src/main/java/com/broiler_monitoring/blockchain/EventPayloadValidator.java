package com.broiler_monitoring.blockchain;

import com.broiler_monitoring.dto.CreateBatchEventRequest;
import com.broiler_monitoring.enumerated.BatchEventType;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@Component
public class EventPayloadValidator {
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Set<String> UPDATE_FIELDS = Set.of("batchNumber", "cross", "placementDate", "timeZone",
            "initialBirdCount", "currentBirdCount", "status", "workshop", "house", "zone", "origin", "hatchDate", "farm", "closeDate");

    public CreateBatchEventRequest parseRequest(String raw) {
        try {
            JsonNode n = json.readTree(raw);
            if (n == null || !n.isObject()) bad("Ожидается объект события");
            fields(n, Set.of("eventType", "occurredAt", "description", "payload"));
            text(n.get("eventType"), false);
            text(n.get("description"), true);
            if (!n.has("payload") || !n.get("payload").isObject()) bad("payload должен быть объектом");
            Instant occurredAt = n.hasNonNull("occurredAt") ? timestamp(n.get("occurredAt")) : null;
            return new CreateBatchEventRequest(BatchEventType.valueOf(n.get("eventType").textValue()), occurredAt,
                    n.hasNonNull("description") ? n.get("description").textValue() : "",
                    json.convertValue(n.get("payload"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}));
        } catch (BlockchainException e) { throw e; }
        catch (Exception e) { throw new BlockchainException("INVALID_EVENT", "Некорректный формат или тип события", false); }
    }

    public Map<String, Object> normalize(BatchEventType type, Map<String, Object> input) {
        if (input == null || type == null || type == BatchEventType.OTHER) bad("Тип или payload события не поддерживается");
        JsonNode n = json.valueToTree(input);
        Set<String> allowed = switch (type.canonical()) {
            case BATCH_CREATED -> Set.of("batchNumber", "cross", "placementDate", "timeZone", "initialBirdCount",
                    "currentBirdCount", "status", "workshop", "house", "zone", "origin", "hatchDate", "farm");
            case VACCINATION -> Set.of("vaccineName", "vaccineLot", "vaccinatedBirdCount", "dose", "doseUnit", "administrationMethod");
            case WEIGHING -> Set.of("sampleSize", "averageWeightGrams");
            case MORTALITY_RECORDED -> Set.of("deadBirdCount", "reason", "currentBirdCountAfter");
            case BATCH_UPDATED -> Set.of("changes");
            case BATCH_COMPLETED -> Set.of("closeDate", "finalBirdCount", "status", "reason");
            case SHIPMENT -> Set.of("shippedBirdCount", "totalWeightGrams", "destination", "documentNumber", "currentBirdCountAfter");
            default -> throw new BlockchainException("INVALID_EVENT", "Тип события не поддерживается", false);
        };
        fields(n, allowed);
        switch (type.canonical()) {
            case BATCH_CREATED -> {
                requiredText(n, "batchNumber"); requiredText(n, "workshop"); requiredText(n, "house");
                timestamp(n.get("placementDate")); requiredText(n, "timeZone");
                try { ZoneId.of(n.get("timeZone").textValue()); } catch (Exception e) { bad("Некорректный timeZone"); }
                integer(n.get("initialBirdCount"), 1); integer(n.get("currentBirdCount"), 0); status(n.get("status"));
                if (n.hasNonNull("hatchDate")) date(n.get("hatchDate"));
                for (String field : List.of("cross", "zone", "origin", "farm")) text(n.get(field), true);
            }
            case WEIGHING -> { integer(n.get("sampleSize"), 1); integer(n.get("averageWeightGrams"), 1); }
            case VACCINATION -> {
                requiredText(n, "vaccineName"); integer(n.get("vaccinatedBirdCount"), 1);
                for (String field : List.of("vaccineLot", "doseUnit", "administrationMethod")) text(n.get(field), true);
                if (n.hasNonNull("dose")) {
                    text(n.get("dose"), false);
                    if (!n.get("dose").textValue().matches("(?:0|[1-9][0-9]*)(?:\\.[0-9]*[1-9])?")
                            || new java.math.BigDecimal(n.get("dose").textValue()).signum() <= 0) bad("Некорректная доза");
                    requiredText(n, "doseUnit");
                }
            }
            case MORTALITY_RECORDED -> {
                integer(n.get("deadBirdCount"), 1); integer(n.get("currentBirdCountAfter"), 0); text(n.get("reason"), true);
            }
            case BATCH_COMPLETED -> {
                timestamp(n.get("closeDate")); integer(n.get("finalBirdCount"), 0); status(n.get("status"));
                if (!"CLOSED".equals(n.get("status").textValue())) bad("Завершённая партия должна иметь статус CLOSED");
                text(n.get("reason"), true);
            }
            case SHIPMENT -> {
                integer(n.get("shippedBirdCount"), 1); integer(n.get("currentBirdCountAfter"), 0);
                if (n.hasNonNull("totalWeightGrams")) integer(n.get("totalWeightGrams"), 1);
                for (String field : List.of("destination", "documentNumber")) text(n.get(field), true);
            }
            case BATCH_UPDATED -> validateChanges(n.get("changes"));
            default -> bad("Тип события не поддерживается");
        }
        Map<String, Object> result = json.convertValue(n, new com.fasterxml.jackson.core.type.TypeReference<>() {});
        for (String key : allowed) result.putIfAbsent(key, null);
        if (type.canonical() == BatchEventType.BATCH_UPDATED) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> changes = (List<Map<String, Object>>) result.get("changes");
            changes.sort(Comparator.comparing(c -> c.get("field").toString()));
        }
        return result;
    }

    private void validateChanges(JsonNode changes) {
        if (changes == null || !changes.isArray() || changes.isEmpty() || changes.size() > UPDATE_FIELDS.size()) bad("Нужен список changes");
        Set<String> seen = new HashSet<>();
        for (JsonNode change : changes) {
            fields(change, Set.of("field", "before", "after")); requiredText(change, "field");
            String field = change.get("field").textValue();
            if (!UPDATE_FIELDS.contains(field) || !seen.add(field) || !change.has("before") || !change.has("after")) bad("Некорректное изменение поля");
            for (String side : List.of("before", "after")) {
                JsonNode v = change.get(side);
                if (v.isNull()) continue;
                if (field.endsWith("BirdCount")) integer(v, 0);
                else if (field.equals("placementDate") || field.equals("closeDate")) timestamp(v);
                else if (field.equals("hatchDate")) date(v);
                else if (field.equals("status")) status(v);
                else { text(v, false); if (field.equals("timeZone")) try { ZoneId.of(v.textValue()); } catch (Exception e) { bad("Некорректный timeZone"); } }
            }
        }
    }

    private void fields(JsonNode n, Set<String> allowed) {
        if (n == null || !n.isObject()) bad("Ожидается JSON-объект");
        n.fieldNames().forEachRemaining(k -> { if (!allowed.contains(k)) bad("Неизвестное поле: " + k); });
    }
    private void requiredText(JsonNode n, String key) { text(n.get(key), false); }
    private void text(JsonNode n, boolean nullable) {
        if ((n == null || n.isNull()) && nullable) return;
        if (n == null || !n.isTextual() || n.textValue().length() > 4000 || (!nullable && n.textValue().isBlank())) bad("Ожидается непустая строка длиной до 4000 символов");
    }
    private void integer(JsonNode n, long minimum) {
        if (n == null || !n.isIntegralNumber() || !n.canConvertToLong() || n.longValue() < minimum || n.longValue() > 9007199254740991L) bad("Некорректное целое значение");
    }
    private void status(JsonNode n) {
        text(n, false);
        if (!Set.of("ACTIVE", "CLOSED", "ARCHIVED").contains(n.textValue())) bad("Некорректный статус партии");
    }
    private Instant timestamp(JsonNode n) {
        text(n, false);
        if (!n.textValue().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z")) bad("Время должно быть в UTC с миллисекундами");
        try { return Instant.parse(n.textValue()); } catch (Exception e) { throw new BlockchainException("INVALID_EVENT", "Некорректная дата", false); }
    }
    private void date(JsonNode n) {
        text(n, false);
        try { LocalDate.parse(n.textValue()); } catch (Exception e) { bad("Некорректная календарная дата"); }
    }
    private void bad(String message) { throw new BlockchainException("INVALID_EVENT", message, false); }
}
