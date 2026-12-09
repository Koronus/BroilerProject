package com.broiler_monitoring.blockchain;

import java.util.UUID;

public final class IntegrityChecker {
    private IntegrityChecker() {}

    public static boolean confirmed(UUID batchId, String hash, ChainGateway.Observation observed, int requiredConfirmations) {
        var anchor = observed.anchor();
        if (anchor.exists() && (!anchor.batchId().equals(batchId) || !anchor.eventHash().equals(hash)))
            throw new BlockchainException("HASH_MISMATCH", "Данные события не соответствуют записи блокчейна", false);
        if (!observed.receiptPresent()) return false;
        if (!observed.successful()) throw new BlockchainException("TRANSACTION_REVERTED", "Транзакция завершилась ошибкой", false);
        if (!observed.canonical()) throw new BlockchainException("CHAIN_REORGANIZED", "Блок транзакции отсутствует в ожидаемой цепочке", false);
        if (!anchor.exists()) throw new BlockchainException("REGISTRATION_NOT_FOUND", "В контракте отсутствует регистрация события", false);
        if (anchor.blockNumber() < 1 || observed.blockNumber() == null || anchor.blockNumber() > observed.blockNumber())
            throw new BlockchainException("CONTRACT_MISMATCH", "Некорректный блок регистрации", false);
        return observed.confirmations() >= requiredConfirmations;
    }
}
