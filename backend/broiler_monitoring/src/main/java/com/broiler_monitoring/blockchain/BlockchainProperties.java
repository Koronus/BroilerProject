package com.broiler_monitoring.blockchain;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Component
@ConfigurationProperties("blockchain")
@Validated
@Getter
@Setter
public class BlockchainProperties {
    public enum Mode { DISABLED, LOCAL, TESTNET }

    @NotNull private Mode mode = Mode.DISABLED;
    private String rpcUrl = "http://127.0.0.1:8545";
    @Min(1) private long chainId = 31337;
    private String contractAddress = "";
    private String privateKey = "";
    @Min(1) private int confirmations = 1;
    @Min(1) private int maxAttempts = 8;
    @NotNull private Duration retryDelay = Duration.ofSeconds(5);
    @NotNull private Duration maxRetryDelay = Duration.ofMinutes(5);
    @NotNull private Duration transactionTimeout = Duration.ofMinutes(5);
    @NotNull private Duration rpcTimeout = Duration.ofSeconds(10);

    public boolean enabled() { return mode != Mode.DISABLED; }
}
