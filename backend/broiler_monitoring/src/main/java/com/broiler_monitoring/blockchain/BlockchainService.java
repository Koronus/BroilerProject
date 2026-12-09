package com.broiler_monitoring.blockchain;

import com.broiler_monitoring.entity.BatchEvent;
import com.broiler_monitoring.repository.BatchEventRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BlockchainService {
    private final BatchEventRepository events;
    private final BlockchainOutboxRepository jobs;
    private final EventHasher hasher;
    private final BlockchainProperties properties;
    private final BlockchainStore store;
    private final ChainGateway chain;
    private final Clock clock;

    public BlockchainService(BatchEventRepository events, BlockchainOutboxRepository jobs, EventHasher hasher,
                             BlockchainProperties properties, BlockchainStore store, ChainGateway chain, Clock clock) {
        this.events = events; this.jobs = jobs; this.hasher = hasher; this.properties = properties;
        this.store = store; this.chain = chain; this.clock = clock;
    }

    /** Called by business services inside the SAME transaction that persists the event. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(BatchEvent event) {
        String hash = hasher.hash(event);
        var existing = jobs.findById(event.getId());
        if (existing.isPresent()) {
            if (!existing.get().getEventHash().equals(hash))
                throw new BlockchainException("EVENT_ID_CONFLICT", "Событие с таким eventId уже содержит другие данные", false);
            return;
        }
        event.setDataHash(hash); event.setBlockchainStatus("QUEUED"); event.setVerificationStatus("NOT_CHECKED");
        BlockchainOutbox job = new BlockchainOutbox(); job.setEventId(event.getId()); job.setEventHash(hash);
        job.setMode(properties.getMode().name()); job.setChainId(properties.getChainId());
        job.setContractAddress(properties.getContractAddress()); job.setNextAttemptAt(clock.instant());
        jobs.save(job);
    }

    @Transactional(readOnly = true)
    public Map<UUID, BlockchainRegistrationView> details(List<BatchEvent> records) {
        Map<UUID, BlockchainOutbox> byId = jobs.findAllById(records.stream().map(BatchEvent::getId).toList())
                .stream().collect(Collectors.toMap(BlockchainOutbox::getEventId, j -> j));
        return records.stream().collect(Collectors.toMap(BatchEvent::getId,
                e -> BlockchainRegistrationView.from(e, byId.get(e.getId()))));
    }

    @Transactional(readOnly = true)
    public BlockchainRegistrationView get(UUID batchId, UUID eventId) {
        var event = owned(batchId, eventId);
        return BlockchainRegistrationView.from(event, jobs.findById(eventId).orElse(null));
    }

    public BlockchainRegistrationView verify(UUID batchId, UUID eventId) {
        get(batchId, eventId); // Ownership check also applies to legacy records.
        var work = store.load(eventId);
        String hash = null;
        try {
            hash = hasher.hash(work.event());
            store.ensureUnchanged(work);
            chain.validateNetwork(work.job());
            var observation = chain.observe(work.job(), eventId);
            boolean confirmed = IntegrityChecker.confirmed(batchId, hash, observation, properties.getConfirmations());
            if (!confirmed) {
                if (Set.of("QUEUED", "SUBMITTED").contains(work.event().getBlockchainStatus())) {
                    store.verification(eventId, hash, "NOT_CHECKED", null);
                    return get(batchId, eventId);
                }
                String code = work.event().getBlockchainStatus().equals("CONFIRMED") ? "REGISTRATION_NOT_FOUND" : "AWAITING_CONFIRMATION";
                throw new BlockchainException(code, "Подтверждённая регистрация пока недоступна", true);
            }
            store.confirmed(eventId, observation);
        } catch (BlockchainException e) {
            store.verification(eventId, hash, e.code().equals("HASH_MISMATCH") ? "MISMATCH" : "UNAVAILABLE", e);
        }
        return get(batchId, eventId);
    }

    @Transactional
    public BlockchainRegistrationView retry(UUID batchId, UUID eventId) {
        var event = owned(batchId, eventId);
        var job = jobs.findById(eventId).orElseThrow(() -> new BlockchainException("LEGACY_SCHEMA", "Историческую имитацию нельзя перерегистрировать как исходное событие", false));
        store.ensureUnchanged(new BlockchainStore.Work(event, job));
        if (!"FAILED".equals(event.getBlockchainStatus())) return BlockchainRegistrationView.from(event, job);
        // Preserve signed bytes, nonce, hash, and original network. No new logical registration.
        event.setBlockchainStatus(job.getSignedTransaction() == null ? "QUEUED" : "SUBMITTED");
        event.setVerificationStatus("NOT_CHECKED"); event.setVerifiedAt(null); event.setErrorCode(null); event.setErrorMessage(null);
        job.setAttemptCount(0); job.setNextAttemptAt(clock.instant());
        if (job.getSignedTransaction() != null) job.setSubmittedAt(clock.instant());
        return BlockchainRegistrationView.from(event, job);
    }

    private BatchEvent owned(UUID batchId, UUID eventId) {
        return events.findById(eventId).filter(e -> e.getBatchId().equals(batchId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Событие партии не найдено"));
    }
}
