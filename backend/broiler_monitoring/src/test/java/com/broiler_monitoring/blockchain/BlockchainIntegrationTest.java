package com.broiler_monitoring.blockchain;

import com.broiler_monitoring.dto.CreateBatchEventRequest;
import com.broiler_monitoring.entity.Batch;
import com.broiler_monitoring.enumerated.BatchEventType;
import com.broiler_monitoring.enumerated.BatchStatus;
import com.broiler_monitoring.repository.BatchEventRepository;
import com.broiler_monitoring.repository.BatchRepository;
import com.broiler_monitoring.service.BatchEventService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.web3j.crypto.Credentials;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.http.HttpService;
import org.web3j.tx.RawTransactionManager;
import org.web3j.tx.response.PollingTransactionReceiptProcessor;

import javax.sql.DataSource;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;

/** Run only with an explicitly provided disposable PostgreSQL database and local Anvil. */
@EnabledIfEnvironmentVariable(named = "BROILER_BLOCKCHAIN_IT", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=${BLOCKCHAIN_TEST_DATABASE_URL}", "spring.datasource.username=broiler_test",
        "spring.datasource.password=broiler_test", "sensor.simulation.enabled=false", "spring.jpa.show-sql=false",
        "blockchain.poll-interval-ms=3600000", "telemetry.influx.url=http://127.0.0.1:1"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BlockchainIntegrationTest {
    // Public, disposable Anvil development account. Never use for real funds.
    private static final String KEY = "ac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80";
    private static String rpc;
    private static String address;
    @Autowired BatchEventService service;
    @Autowired BlockchainService blockchain;
    @Autowired BlockchainWorker worker;
    @Autowired BlockchainStore store;
    @Autowired ChainGateway chain;
    @Autowired BlockchainProperties properties;
    @Autowired BatchRepository batches;
    @Autowired BatchEventRepository events;
    @Autowired BlockchainOutboxRepository jobs;
    @Autowired EventHasher hasher;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired DataSource dataSource;
    @Autowired Clock clock;
    @LocalServerPort int port;

    @DynamicPropertySource static void network(DynamicPropertyRegistry registry) throws Exception {
        String database = System.getenv("BLOCKCHAIN_TEST_DATABASE_URL");
        if (database == null || !database.contains("broiler_blockchain_test")) throw new IllegalStateException("Use a disposable broiler_blockchain_test database");
        rpc = System.getenv().getOrDefault("BLOCKCHAIN_TEST_RPC_URL", "http://127.0.0.1:18545");
        if (!Set.of("127.0.0.1", "localhost").contains(URI.create(rpc).getHost())) throw new IllegalStateException("Tests require a local node");
        Web3j node = Web3j.build(new HttpService(rpc));
        try {
            assertThat(node.ethChainId().send().getChainId()).isEqualTo(BigInteger.valueOf(31337));
            String bytecode;
            try (var input = BlockchainIntegrationTest.class.getResourceAsStream("/blockchain/BatchEventRegistry.json")) {
                bytecode = new ObjectMapper().readTree(input).get("bytecode").textValue();
            }
            var manager = new RawTransactionManager(node, Credentials.create(KEY), 31337L);
            var sent = manager.sendTransaction(node.ethGasPrice().send().getGasPrice(), BigInteger.valueOf(1_000_000), "", bytecode, BigInteger.ZERO);
            if (sent.hasError()) throw new IllegalStateException("Test contract deployment rejected");
            var receipt = new PollingTransactionReceiptProcessor(node, 100, 100).waitForTransactionReceipt(sent.getTransactionHash());
            assertThat(receipt.isStatusOK()).isTrue(); address = receipt.getContractAddress();
        } finally { node.shutdown(); }
        registry.add("blockchain.mode", () -> "LOCAL"); registry.add("blockchain.rpc-url", () -> rpc);
        registry.add("blockchain.chain-id", () -> 31337); registry.add("blockchain.contract-address", () -> address);
        registry.add("blockchain.private-key", () -> KEY);
    }

    private UUID batch() {
        Batch b = new Batch(); b.setBatchNumber("BC-TEST-" + UUID.randomUUID()); b.setStatus(BatchStatus.ACTIVE);
        b.setWorkshop("Test"); b.setHouse("Test"); b.setPlacementDate(LocalDateTime.now().minusDays(1));
        b.setInitialBirdCount(1000); b.setCurrentBirdCount(1000);
        return batches.saveAndFlush(b).getId();
    }
    private CreateBatchEventRequest request() { return new CreateBatchEventRequest(BatchEventType.WEIGHING, null, "Контрольное взвешивание", Map.of("sampleSize", 100, "averageWeightGrams", 1850)); }
    private UUID create(UUID batch) { return service.createEvent(batch, request(), UUID.randomUUID(), null).id(); }
    private void confirm(UUID id) {
        worker.process(id);
        for (int i = 0; i < 50 && !events.findById(id).orElseThrow().getBlockchainStatus().equals("CONFIRMED"); i++) {
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            worker.process(id);
        }
        assertThat(events.findById(id).orElseThrow().getBlockchainStatus()).isEqualTo("CONFIRMED");
    }

    @Test @Order(1) void registersRealTransactionAndDetectsTamperedSource() {
        UUID batch = batch(); UUID id = create(batch); confirm(id);
        var result = blockchain.verify(batch, id);
        assertThat(result.verificationStatus()).isEqualTo("MATCH"); assertThat(result.mode()).isEqualTo("LOCAL");
        assertThat(result.transactionHash()).startsWith("0x").hasSize(66); assertThat(result.blockNumber()).isPositive();
        jdbc.update("UPDATE batch_events SET payload = jsonb_set(payload, '{averageWeightGrams}', '2000'::jsonb) WHERE id = ?", id);
        assertThat(blockchain.verify(batch, id).verificationStatus()).isEqualTo("MISMATCH");
        // Changing BOTH local digest copies still cannot forge the on-chain commitment.
        String forged = hasher.hash(events.findById(id).orElseThrow());
        jdbc.update("UPDATE batch_events SET data_hash = ? WHERE id = ?", forged, id);
        jdbc.update("UPDATE blockchain_outbox SET event_hash = ? WHERE event_id = ?", forged, id);
        assertThat(blockchain.verify(batch, id).verificationStatus()).isEqualTo("MISMATCH");
    }

    @Test @Order(2) void identicalRequestIsIdempotentAndConflictingRequestIsRejected() {
        UUID batch = batch(); UUID key = UUID.randomUUID();
        var first = service.createEvent(batch, request(), key, null);
        var again = service.createEvent(batch, request(), key, null);
        assertThat(again.id()).isEqualTo(first.id()); assertThat(again.registeredAt()).isEqualTo(first.registeredAt());
        assertThat(service.getEvents(batch)).hasSize(1);
        assertThatThrownBy(() -> service.createEvent(batch, new CreateBatchEventRequest(BatchEventType.WEIGHING, null,
                "Different", request().payload()), key, null)).isInstanceOf(BlockchainException.class);
    }

    @Test @Order(3) void eventAndOutboxRollBackTogether() {
        UUID batch = batch(); UUID key = UUID.randomUUID();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> {
            service.createEvent(batch, request(), key, null); throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(events.existsById(key)).isFalse(); assertThat(jobs.existsById(key)).isFalse();
    }

    @Test @Order(4) void concurrentWritersGetUniqueSequentialNumbers() throws Exception {
        UUID batch = batch();
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 8; i++) futures.add(pool.submit(() -> create(batch)));
            for (var future : futures) future.get(20, TimeUnit.SECONDS);
        }
        assertThat(service.getEvents(batch)).extracting(e -> e.sequence()).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
    }

    @Test @Order(5) void timeoutAfterBroadcastReconcilesOriginalTransactionWithoutDuplicate() {
        UUID batch = batch(); UUID id = create(batch);
        ChainGateway lostResponse = new DelegatingGateway(chain) {
            @Override public void broadcast(Signed signed) {
                super.broadcast(signed); throw new BlockchainException("RPC_UNAVAILABLE", "Lost response after acceptance", true);
            }
        };
        new BlockchainWorker(dataSource, properties, store, lostResponse, clock).process(id);
        var before = jobs.findById(id).orElseThrow();
        assertThat(before.getSignedTransaction()).isNotBlank();
        confirm(id);
        var after = jobs.findById(id).orElseThrow();
        assertThat(after.getTransactionHash()).isEqualTo(before.getTransactionHash());
        assertThat(after.getNonce()).isEqualTo(before.getNonce());
        assertThat(after.getAttemptCount()).isEqualTo(1);
        assertThat(blockchain.verify(batch, id).verificationStatus()).isEqualTo("MATCH");
    }

    @Test @Order(6) void rpcOutageHasBoundedRetriesAndManualRetryPreservesEvent() {
        UUID batch = batch(); UUID id = create(batch);
        ChainGateway offline = new DelegatingGateway(chain) {
            @Override public void validateNetwork(BlockchainOutbox job) { throw new BlockchainException("RPC_UNAVAILABLE", "Offline", true); }
        };
        var failing = new BlockchainWorker(dataSource, properties, store, offline, clock);
        for (int i = 0; i < properties.getMaxAttempts(); i++) failing.process(id);
        assertThat(events.findById(id).orElseThrow().getBlockchainStatus()).isEqualTo("FAILED");
        assertThat(jobs.findById(id).orElseThrow().getAttemptCount()).isEqualTo(properties.getMaxAttempts());
        blockchain.retry(batch, id); confirm(id);
        assertThat(service.getEvents(batch)).hasSize(1);
    }

    @Test @Order(7) void apiAcceptsIdempotencyHeaderAndReturnsVerificationMetadata() throws Exception {
        UUID batch = batch(); UUID key = UUID.randomUUID();
        String body = "{\"eventType\":\"WEIGHING\",\"occurredAt\":\"2026-12-09T08:00:00.000Z\",\"description\":\"test\",\"payload\":{\"sampleSize\":100,\"averageWeightGrams\":1850}}";
        try (HttpClient http = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/batches/" + batch + "/events"))
                    .header("Content-Type", "application/json").header("Idempotency-Key", key.toString()).POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var tree = new ObjectMapper().readTree(response.body());
            assertThat(tree.get("blockchain").get("canonicalization").textValue()).isEqualTo("JCS-RFC8785");
            assertThat(tree.get("registeredAt").textValue()).endsWith("Z");
            assertThat(http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            assertThat(service.getEvents(batch)).hasSize(1);
        }
    }

    @Test @Order(8) void wrongNetworkIsNotReportedAsTampering() throws Exception {
        BlockchainProperties wrong = new BlockchainProperties(); wrong.setMode(BlockchainProperties.Mode.LOCAL);
        wrong.setChainId(99999); wrong.setContractAddress(address); wrong.setPrivateKey(KEY); wrong.setRpcUrl(rpc);
        EvmChainGateway gateway = new EvmChainGateway(wrong);
        try {
            BlockchainOutbox job = new BlockchainOutbox(); job.setChainId(99999); job.setContractAddress(address); job.setMode("LOCAL");
            assertThatThrownBy(() -> gateway.validateNetwork(job)).isInstanceOfSatisfying(BlockchainException.class,
                    e -> assertThat(e.code()).isEqualTo("CHAIN_MISMATCH"));
        } finally { gateway.close(); }
    }

    @Test @Order(9) void revertedChainDoesNotKeepAStaleIntegrityConfirmation() throws Exception {
        String snapshot = rpc("evm_snapshot", "[]");
        UUID batch = batch(); UUID id = create(batch); confirm(id);
        assertThat(rpc("evm_revert", "[" + snapshot + "]")).isEqualTo("true");
        var result = blockchain.verify(batch, id);
        assertThat(result.verificationStatus()).isEqualTo("UNAVAILABLE");
        assertThat(result.error().code()).isEqualTo("REGISTRATION_NOT_FOUND");
    }

    private String rpc(String method, String params) throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create(rpc)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}")).build();
            var response = new ObjectMapper().readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
            assertThat(response.has("error")).isFalse();
            return response.get("result").toString();
        }
    }

    private static class DelegatingGateway implements ChainGateway {
        private final ChainGateway target;
        DelegatingGateway(ChainGateway target) { this.target = target; }
        public void validateNetwork(BlockchainOutbox job) { target.validateNetwork(job); }
        public BigInteger pendingNonce() { return target.pendingNonce(); }
        public Signed sign(UUID batchId, UUID eventId, String eventHash, BigInteger nonce) { return target.sign(batchId, eventId, eventHash, nonce); }
        public void broadcast(Signed signed) { target.broadcast(signed); }
        public Observation observe(BlockchainOutbox job, UUID eventId) { return target.observe(job, eventId); }
    }
}
