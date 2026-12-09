package com.broiler_monitoring.Controller;

import com.broiler_monitoring.dto.BatchEventDto;
import com.broiler_monitoring.service.BatchEventService;
import com.broiler_monitoring.blockchain.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/batches/{batchId}/events")
public class BatchEventController {

    private final BatchEventService service;
    private final BlockchainService blockchain;
    private final EventPayloadValidator validator;

    public BatchEventController(BatchEventService service, BlockchainService blockchain, EventPayloadValidator validator) {
        this.service = service;
        this.blockchain = blockchain;
        this.validator = validator;
    }

    @GetMapping
    public List<BatchEventDto> getEvents(@PathVariable UUID batchId) {
        return service.getEvents(batchId);
    }

    @PostMapping(consumes = "application/json")
    public BatchEventDto createEvent(
            @PathVariable UUID batchId,
            @RequestBody String request,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID eventId
    ) {
        if (request.length() > 65536) throw new BlockchainException("INVALID_EVENT", "Событие превышает 64 КБ", false);
        return service.createEvent(batchId, validator.parseRequest(request), eventId == null ? UUID.randomUUID() : eventId, null);
    }

    @GetMapping("/{eventId}/blockchain")
    public BlockchainRegistrationView registration(@PathVariable UUID batchId, @PathVariable UUID eventId) {
        return blockchain.get(batchId, eventId);
    }

    @PostMapping("/{eventId}/verify")
    public BlockchainRegistrationView verify(@PathVariable UUID batchId, @PathVariable UUID eventId) {
        return blockchain.verify(batchId, eventId);
    }

    @PostMapping("/{eventId}/retry")
    public BlockchainRegistrationView retry(@PathVariable UUID batchId, @PathVariable UUID eventId) {
        return blockchain.retry(batchId, eventId);
    }

    @ExceptionHandler(BlockchainException.class)
    public ProblemDetail blockchainError(BlockchainException e) {
        HttpStatus status = java.util.Set.of("INVALID_EVENT", "UNSUPPORTED_SCHEMA_VERSION").contains(e.code())
                ? HttpStatus.BAD_REQUEST : HttpStatus.CONFLICT;
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setProperty("code", e.code()); problem.setProperty("retryable", e.retryable());
        return problem;
    }
}
