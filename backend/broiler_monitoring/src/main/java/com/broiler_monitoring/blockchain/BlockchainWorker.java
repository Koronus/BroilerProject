package com.broiler_monitoring.blockchain;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.UUID;

@Component
public class BlockchainWorker {
    private static final Logger log = LoggerFactory.getLogger(BlockchainWorker.class);
    // Session-level lock serializes signing/broadcast across application instances.
    private static final long SIGNER_LOCK = 0x42524f494c4552L;
    private final DataSource dataSource;
    private final BlockchainProperties properties;
    private final BlockchainStore store;
    private final ChainGateway chain;
    private final Clock clock;

    public BlockchainWorker(DataSource dataSource, BlockchainProperties properties, BlockchainStore store,
                            ChainGateway chain, Clock clock) {
        this.dataSource = dataSource; this.properties = properties; this.store = store; this.chain = chain; this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${blockchain.poll-interval-ms:5000}")
    public void tick() {
        if (!properties.enabled()) return;
        try (Connection connection = dataSource.getConnection()) {
            if (!lock(connection, "pg_try_advisory_lock")) return;
            try { store.nextDue().ifPresent(this::process); }
            finally {
                try { lock(connection, "pg_advisory_unlock"); }
                catch (SQLException e) { connection.abort(Runnable::run); throw e; }
            }
        } catch (Exception e) {
            // Do not log request/transaction bodies or configuration containing keys.
            log.warn("Blockchain worker could not finish a cycle ({})", e.getClass().getSimpleName());
        }
    }

    private boolean lock(Connection connection, String function) throws SQLException {
        try (var statement = connection.prepareStatement("select " + function + "(?)")) {
            statement.setLong(1, SIGNER_LOCK);
            try (var result = statement.executeQuery()) { result.next(); return result.getBoolean(1); }
        }
    }

    void process(UUID id) {
        if (!properties.enabled()) return;
        boolean broadcastAttempted = false;
        try {
            var work = store.bindDisabled(id);
            store.ensureUnchanged(work);
            chain.validateNetwork(work.job());
            var observed = chain.observe(work.job(), id);
            if (IntegrityChecker.confirmed(work.event().getBatchId(), work.job().getEventHash(), observed, properties.getConfirmations())) {
                store.confirmed(id, observed); return;
            }
            if (observed.receiptPresent()) { store.waitForConfirmations(id); return; }
            if (work.job().getSubmittedAt() != null && !clock.instant().isBefore(work.job().getSubmittedAt().plus(properties.getTransactionTimeout())))
                throw new BlockchainException("TRANSACTION_TIMEOUT", "Истекло время ожидания транзакции; проверьте сеть перед повтором", false);
            if (work.job().getAttemptCount() >= properties.getMaxAttempts())
                throw new BlockchainException("RETRY_LIMIT_EXCEEDED", "Исчерпано число попыток регистрации", false);
            if (work.job().getSignedTransaction() == null) {
                var nonce = store.nextNonce(chain.pendingNonce());
                var signed = chain.sign(work.event().getBatchId(), id, work.job().getEventHash(), nonce);
                store.signed(id, signed); // Commits raw bytes and nonce BEFORE the network call.
                work = store.load(id);
            }
            store.beforeBroadcast(id);
            broadcastAttempted = true;
            chain.broadcast(new ChainGateway.Signed(work.job().getSignedTransaction(), work.job().getTransactionHash(), work.job().getNonce()));
        } catch (BlockchainException e) { store.failure(id, e, !broadcastAttempted); }
        catch (RuntimeException e) {
            // Database failures must not be mislabeled as chain errors; persisted raw tx is reconciled on restart.
            throw e;
        }
    }
}
