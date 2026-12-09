package com.broiler_monitoring.blockchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import okhttp3.OkHttpClient;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.*;
import org.web3j.abi.datatypes.generated.Bytes16;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Hash;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.Response;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.protocol.http.HttpService;
import org.web3j.utils.Numeric;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Component
public class EvmChainGateway implements ChainGateway {
    private final BlockchainProperties properties;
    private final Web3j web3;
    private final Credentials credentials;
    private final String runtimeBytecode;

    public EvmChainGateway(BlockchainProperties properties) throws IOException {
        this.properties = properties;
        if (properties.getRpcTimeout().isNegative() || properties.getRpcTimeout().isZero()
                || properties.getRetryDelay().isNegative() || properties.getRetryDelay().isZero()
                || properties.getMaxRetryDelay().compareTo(properties.getRetryDelay()) < 0
                || properties.getTransactionTimeout().isNegative() || properties.getTransactionTimeout().isZero())
            throw new IllegalArgumentException("Blockchain timeouts and retry delays must be positive");
        if (!properties.enabled()) { web3 = null; credentials = null; runtimeBytecode = null; return; }
        if (!properties.getContractAddress().matches("0x[0-9a-fA-F]{40}")
                || !properties.getPrivateKey().matches("(?:0x)?[0-9a-fA-F]{64}"))
            throw new IllegalArgumentException("BLOCKCHAIN_CONTRACT_ADDRESS and BLOCKCHAIN_PRIVATE_KEY must be configured");
        if (properties.getChainId() == 1) throw new IllegalArgumentException("Only development/test networks are supported");
        credentials = Credentials.create(properties.getPrivateKey());
        OkHttpClient http = new OkHttpClient.Builder().callTimeout(properties.getRpcTimeout())
                .connectTimeout(properties.getRpcTimeout()).readTimeout(properties.getRpcTimeout()).build();
        web3 = Web3j.build(new HttpService(properties.getRpcUrl(), http, false));
        try (var input = new ClassPathResource("blockchain/BatchEventRegistry.json").getInputStream()) {
            runtimeBytecode = new ObjectMapper().readTree(input).get("runtimeBytecode").textValue();
        }
    }

    @Override public void validateNetwork(BlockchainOutbox job) {
        requireEnabled();
        if (job.getChainId() != properties.getChainId() || !job.getMode().equals(properties.getMode().name())
                || !job.getContractAddress().equalsIgnoreCase(properties.getContractAddress()))
            throw error("CHAIN_MISMATCH", "Сеть или контракт задания отличаются от конфигурации", false);
        try {
            if (checked(web3.ethChainId().send()).getChainId().longValueExact() != job.getChainId())
                throw error("CHAIN_MISMATCH", "RPC подключён к другой сети", false);
            String code = checked(web3.ethGetCode(job.getContractAddress(), DefaultBlockParameterName.LATEST).send()).getCode();
            if (!Numeric.cleanHexPrefix(code).equalsIgnoreCase(Numeric.cleanHexPrefix(runtimeBytecode)))
                throw error("CONTRACT_MISMATCH", "Код контракта отсутствует или не соответствует реестру событий", false);
            var values = call(new Function("writer", List.of(), List.of(new TypeReference<Address>() {})));
            if (values.size() != 1 || !values.getFirst().getValue().toString().equalsIgnoreCase(credentials.getAddress()))
                throw error("CONTRACT_MISMATCH", "Аккаунт не является регистратором этого контракта", false);
        } catch (IOException e) { throw unavailable(); }
    }

    @Override public BigInteger pendingNonce() {
        requireEnabled();
        try { return checked(web3.ethGetTransactionCount(credentials.getAddress(), DefaultBlockParameterName.PENDING).send()).getTransactionCount(); }
        catch (IOException e) { throw unavailable(); }
    }

    @Override public Signed sign(UUID batchId, UUID eventId, String eventHash, BigInteger nonce) {
        requireEnabled();
        try {
            String data = FunctionEncoder.encode(new Function("register", List.of(bytes16(batchId), bytes16(eventId),
                    new Bytes32(Numeric.hexStringToByteArray(eventHash))), List.of()));
            BigInteger gasPrice = checked(web3.ethGasPrice().send()).getGasPrice();
            RawTransaction tx = RawTransaction.createTransaction(nonce, gasPrice, BigInteger.valueOf(250_000),
                    properties.getContractAddress(), BigInteger.ZERO, data);
            byte[] raw = TransactionEncoder.signMessage(tx, properties.getChainId(), credentials);
            return new Signed(Numeric.toHexString(raw), Numeric.toHexString(Hash.sha3(raw)), nonce);
        } catch (IOException e) { throw unavailable(); }
    }

    @Override public void broadcast(Signed signed) {
        requireEnabled();
        if (!Hash.sha3(signed.raw()).equalsIgnoreCase(signed.hash()))
            throw error("INVALID_TRANSACTION", "Подписанная транзакция не соответствует идентификатору", false);
        try {
            var response = web3.ethSendRawTransaction(signed.raw()).send();
            if (response.hasError()) {
                String message = response.getError().getMessage().toLowerCase(Locale.ROOT);
                if (message.contains("already known") || message.contains("known transaction")) return;
                if (message.contains("nonce too low")) return; // Reconcile receipt on the next poll; never invent a new nonce.
                if (message.contains("insufficient funds")) throw error("INSUFFICIENT_FUNDS", "Недостаточно тестовых средств", false);
                throw error("TRANSACTION_REJECTED", "RPC отклонил транзакцию", false);
            }
            if (!signed.hash().equalsIgnoreCase(response.getTransactionHash()))
                throw error("INVALID_TRANSACTION", "RPC вернул другой идентификатор транзакции", false);
        } catch (IOException e) { throw unavailable(); }
    }

    @Override public Observation observe(BlockchainOutbox job, UUID eventId) {
        requireEnabled();
        try {
            List<Type> values = call(new Function("getRegistration", List.of(bytes16(eventId)), List.of(
                    new TypeReference<Bool>() {}, new TypeReference<Bytes16>() {}, new TypeReference<Bytes32>() {}, new TypeReference<Uint256>() {})));
            if (values.size() != 4) throw error("CONTRACT_MISMATCH", "Неверный ответ контракта", false);
            Anchor anchor = new Anchor((Boolean) values.get(0).getValue(), uuid((byte[]) values.get(1).getValue()),
                    Numeric.toHexStringNoPrefix((byte[]) values.get(2).getValue()), ((BigInteger) values.get(3).getValue()).longValueExact());
            if (job.getTransactionHash() == null) return new Observation(anchor, false, false, false, 0, null, null);
            var receipt = checked(web3.ethGetTransactionReceipt(job.getTransactionHash()).send()).getTransactionReceipt();
            if (receipt.isEmpty()) return new Observation(anchor, false, false, false, 0, null, null);
            TransactionReceipt r = receipt.get();
            var block = checked(web3.ethGetBlockByNumber(DefaultBlockParameter.valueOf(r.getBlockNumber()), false).send()).getBlock();
            boolean canonical = block != null && block.getHash().equalsIgnoreCase(r.getBlockHash())
                    && (job.getBlockHash() == null || job.getBlockHash().equalsIgnoreCase(r.getBlockHash()))
                    && properties.getContractAddress().equalsIgnoreCase(r.getTo())
                    && credentials.getAddress().equalsIgnoreCase(r.getFrom());
            long confirmations = canonical ? checked(web3.ethBlockNumber().send()).getBlockNumber().subtract(r.getBlockNumber()).longValueExact() + 1 : 0;
            return new Observation(anchor, true, r.isStatusOK(), canonical, confirmations,
                    r.getBlockNumber().longValueExact(), r.getBlockHash());
        } catch (IOException e) { throw unavailable(); }
    }

    private List<Type> call(Function function) throws IOException {
        var result = checked(web3.ethCall(Transaction.createEthCallTransaction(credentials.getAddress(),
                properties.getContractAddress(), FunctionEncoder.encode(function)), DefaultBlockParameterName.LATEST).send());
        if (result.isReverted()) throw error("CONTRACT_MISMATCH", "Вызов контракта отклонён", false);
        return FunctionReturnDecoder.decode(result.getValue(), function.getOutputParameters());
    }

    private <T extends Response<?>> T checked(T response) {
        if (response.hasError()) throw error("RPC_ERROR", "Ошибка ответа блокчейн-узла", true);
        return response;
    }
    private void requireEnabled() {
        if (web3 == null) throw error("BLOCKCHAIN_DISABLED", "Блокчейн-регистрация отключена", false);
    }
    public static Bytes16 bytes16(UUID id) {
        return new Bytes16(ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array());
    }
    private static UUID uuid(byte[] bytes) { ByteBuffer b = ByteBuffer.wrap(bytes); return new UUID(b.getLong(), b.getLong()); }
    private BlockchainException error(String code, String message, boolean retryable) { return new BlockchainException(code, message, retryable); }
    private BlockchainException unavailable() { return error("RPC_UNAVAILABLE", "Блокчейн-узел временно недоступен", true); }
    @PreDestroy public void close() { if (web3 != null) web3.shutdown(); }
}
