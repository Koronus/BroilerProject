package com.broiler_monitoring.blockchain;

public class BlockchainException extends RuntimeException {
    private final String code;
    private final boolean retryable;

    public BlockchainException(String code, String message, boolean retryable) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }

    public String code() { return code; }
    public boolean retryable() { return retryable; }
}
