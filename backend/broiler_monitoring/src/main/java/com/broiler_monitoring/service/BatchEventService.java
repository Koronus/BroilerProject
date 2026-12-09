package com.broiler_monitoring.service;

import com.broiler_monitoring.blockchain.*;
import com.broiler_monitoring.dto.BatchEventDto;
import com.broiler_monitoring.dto.CreateBatchEventRequest;
import com.broiler_monitoring.entity.BatchEvent;
import com.broiler_monitoring.repository.BatchEventRepository;
import com.broiler_monitoring.repository.BatchRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class BatchEventService {
    public record Actor(UUID id, String name) {}
    private final BatchEventRepository repository;
    private final BatchRepository batches;
    private final BlockchainService blockchain;
    private final EventPayloadValidator validator;
    private final EventHasher hasher;
    private final Clock clock;

    public BatchEventService(BatchEventRepository repository, BatchRepository batches, BlockchainService blockchain,
                             EventPayloadValidator validator, EventHasher hasher, Clock clock) {
        this.repository = repository; this.batches = batches; this.blockchain = blockchain;
        this.validator = validator; this.hasher = hasher; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<BatchEventDto> getEvents(UUID batchId) {
        if (!batches.existsById(batchId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Партия не найдена");
        var records = repository.findByBatchIdOrderBySequenceAsc(batchId);
        var details = blockchain.details(records);
        return records.stream().map(e -> BatchEventDto.from(e, details.get(e.getId()))).toList();
    }

    @Transactional
    public BatchEventDto createEvent(UUID batchId, CreateBatchEventRequest request) {
        return createEvent(batchId, request, UUID.randomUUID(), null);
    }

    /** Actor must come from trusted server context, not a browser-supplied identity. */
    @Transactional
    public BatchEventDto createEvent(UUID batchId, CreateBatchEventRequest request, UUID eventId, Actor actor) {
        // Lock the parent even for an empty history; max(sequence) alone is not atomic.
        batches.findByIdForUpdate(batchId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Партия не найдена"));
        if (request == null || request.eventType() == null || eventId == null || eventId.equals(new UUID(0, 0)))
            throw new BlockchainException("INVALID_EVENT", "Тип и идентификатор события обязательны", false);
        var payload = validator.normalize(request.eventType(), request.payload());
        String description = request.description() == null ? "" : request.description();
        if (description.length() > 4000 || (actor != null && actor.name() != null && actor.name().length() > 255))
            throw new BlockchainException("INVALID_EVENT", "Превышена длина описания или имени инициатора", false);
        if (request.occurredAt() != null && request.occurredAt().getNano() % 1_000_000 != 0)
            throw new BlockchainException("INVALID_EVENT", "Время события должно иметь точность миллисекунд", false);
        var existing = repository.findById(eventId);
        if (existing.isPresent()) {
            BatchEvent e = existing.get();
            if (!e.getBatchId().equals(batchId) || !"1.0".equals(e.getSchemaVersion())
                    || e.getEventType() != request.eventType().canonical() || !Objects.equals(e.getDescription(), description)
                    || !hasher.canonicalize(hasher.write(e.getPayload())).equals(hasher.canonicalize(hasher.write(payload)))
                    || (request.occurredAt() != null && !request.occurredAt().equals(e.getOccurredAt()))
                    || !Objects.equals(e.getActorId(), actor == null ? null : actor.id())
                    || !Objects.equals(e.getActorName(), actor == null ? null : actor.name()))
                throw new BlockchainException("EVENT_ID_CONFLICT", "Идентификатор уже используется для другого события", false);
            return BatchEventDto.from(e, blockchain.get(batchId, eventId));
        }
        int nextSequence = Math.addExact(repository.findTopByBatchIdOrderBySequenceDesc(batchId).map(BatchEvent::getSequence).orElse(0), 1);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        BatchEvent event = new BatchEvent(); event.setId(eventId); event.setBatchId(batchId);
        event.setSequence(nextSequence); event.setSchemaVersion("1.0"); event.setEventType(request.eventType().canonical());
        event.setOccurredAt(request.occurredAt() == null ? now : request.occurredAt()); event.setRegisteredAt(now);
        event.setDescription(description); event.setPayload(payload);
        event.setActorId(actor == null ? null : actor.id()); event.setActorName(actor == null ? null : actor.name());
        // Assigned UUIDs may use JPA merge: enqueue the returned managed instance.
        BatchEvent saved = repository.saveAndFlush(event);
        blockchain.enqueue(saved);
        return BatchEventDto.from(saved, blockchain.get(batchId, eventId));
    }
}
