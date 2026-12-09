package com.broiler_monitoring.blockchain;

import com.broiler_monitoring.entity.BatchEvent;
import com.broiler_monitoring.repository.BatchEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Short database transactions; RPC and signing are always performed by callers outside them. */
@Service
public class BlockchainStore {
    public record Work(BatchEvent event, BlockchainOutbox job) {}
    private final BatchEventRepository events;
    private final BlockchainOutboxRepository jobs;
    private final EventHasher hasher;
    private final BlockchainProperties properties;
    private final Clock clock;

    public BlockchainStore(BatchEventRepository events, BlockchainOutboxRepository jobs,
                           EventHasher hasher, BlockchainProperties properties, Clock clock) {
        this.events = events; this.jobs = jobs; this.hasher = hasher; this.properties = properties; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Optional<UUID> nextDue() { return jobs.findDue(clock.instant()).stream().findFirst(); }

    @Transactional(readOnly = true)
    public Work load(UUID id) {
        return new Work(events.findById(id).orElseThrow(), jobs.findById(id).orElseThrow(() ->
                new BlockchainException("LEGACY_SCHEMA", "Тестовая запись не зарегистрирована по протоколу 1.0", false)));
    }

    @Transactional
    public Work bindDisabled(UUID id) {
        Work w = load(id);
        if (w.job().getMode().equals("DISABLED") && w.job().getSignedTransaction() == null) {
            w.job().setMode(properties.getMode().name()); w.job().setChainId(properties.getChainId());
            w.job().setContractAddress(properties.getContractAddress());
        }
        return w;
    }

    @Transactional(readOnly = true)
    public BigInteger nextNonce(BigInteger networkNonce) {
        BigInteger reserved = jobs.highestReservedNonce(properties.getChainId());
        return reserved == null ? networkNonce : networkNonce.max(reserved.add(BigInteger.ONE));
    }

    @Transactional
    public void signed(UUID id, ChainGateway.Signed signed) {
        Work w = load(id); ensureUnchanged(w);
        if (w.job().getSignedTransaction() != null) throw new IllegalStateException("Transaction already signed");
        w.job().setSignedTransaction(signed.raw()); w.job().setTransactionHash(signed.hash());
        w.job().setNonce(signed.nonce()); w.job().setSubmittedAt(now());
        w.event().setBlockchainTxId(signed.hash()); w.event().setBlockchainStatus("SUBMITTED");
    }

    @Transactional
    public void beforeBroadcast(UUID id) {
        Work w = load(id); ensureUnchanged(w);
        w.job().setAttemptCount(w.job().getAttemptCount() + 1);
        w.job().setNextAttemptAt(clock.instant().plusMillis(backoffMillis(w.job().getAttemptCount())));
        clearError(w.event());
    }

    @Transactional
    public void waitForConfirmations(UUID id) {
        Work w = load(id);
        w.job().setNextAttemptAt(clock.instant().plus(properties.getRetryDelay()));
    }

    @Transactional
    public void confirmed(UUID id, ChainGateway.Observation observed) {
        Work w = load(id); ensureUnchanged(w);
        w.job().setBlockNumber(observed.blockNumber()); w.job().setBlockHash(observed.blockHash());
        w.event().setBlockchainStatus("CONFIRMED"); w.event().setVerificationStatus("MATCH");
        w.event().setVerifiedAt(now()); clearError(w.event());
    }

    @Transactional
    public void failure(UUID id, BlockchainException failure, boolean countAttempt) {
        Work w = load(id);
        // A pre-broadcast failure is a real attempt too; otherwise RPC outages could retry forever.
        if (countAttempt) w.job().setAttemptCount(w.job().getAttemptCount() + 1);
        boolean retry = failure.retryable() && w.job().getAttemptCount() < properties.getMaxAttempts();
        if (!retry) w.event().setBlockchainStatus("FAILED");
        w.event().setErrorCode(failure.code()); w.event().setErrorMessage(failure.getMessage());
        w.event().setVerificationStatus(failure.code().equals("HASH_MISMATCH") ? "MISMATCH" : "UNAVAILABLE");
        w.event().setVerifiedAt(now());
        w.job().setNextAttemptAt(clock.instant().plusMillis(backoffMillis(w.job().getAttemptCount())));
    }

    @Transactional
    public void verification(UUID id, String checkedHash, String status, BlockchainException error) {
        Work w = load(id);
        String currentHash;
        try { currentHash = hasher.hash(w.event()); } catch (BlockchainException e) { currentHash = null; }
        if (checkedHash != null && !checkedHash.equals(currentHash)) {
            status = "MISMATCH"; error = new BlockchainException("HASH_MISMATCH", "Данные изменились во время проверки", false);
        }
        w.event().setVerificationStatus(status); w.event().setVerifiedAt(now());
        if (error == null) clearError(w.event());
        else { w.event().setErrorCode(error.code()); w.event().setErrorMessage(error.getMessage()); }
    }

    public void ensureUnchanged(Work w) {
        if (!hasher.hash(w.event()).equals(w.job().getEventHash()) || !w.job().getEventHash().equals(w.event().getDataHash()))
            throw new BlockchainException("HASH_MISMATCH", "Данные события изменены после постановки на регистрацию", false);
    }
    private void clearError(BatchEvent e) { e.setErrorCode(null); e.setErrorMessage(null); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MILLIS); }
    private long backoffMillis(int attempt) {
        long base = properties.getRetryDelay().toMillis();
        long max = properties.getMaxRetryDelay().toMillis();
        long exponential = base * (1L << Math.min(20, Math.max(0, attempt - 1)));
        long capped = Math.min(max, exponential < 0 ? max : exponential);
        return Math.max(1, (long) (capped * ThreadLocalRandom.current().nextDouble(0.8, 1.0)));
    }
}
