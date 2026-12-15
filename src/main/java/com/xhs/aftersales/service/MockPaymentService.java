package com.xhs.aftersales.service;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class MockPaymentService {

    private final ConcurrentHashMap<String, String> processedTx = new ConcurrentHashMap<>();
    private final AtomicInteger externalInvocationCount = new AtomicInteger(0);
    private final AtomicInteger actualSettlementCount = new AtomicInteger(0);
    private final AtomicInteger remainingInjectedFailures = new AtomicInteger(0);
    private final ConcurrentHashMap<String, BigDecimal> settledAmounts = new ConcurrentHashMap<>();

    public void injectConsecutiveFailures(int count) {
        remainingInjectedFailures.set(Math.max(count, 0));
    }

    public void resetStats() {
        processedTx.clear();
        settledAmounts.clear();
        externalInvocationCount.set(0);
        actualSettlementCount.set(0);
        remainingInjectedFailures.set(0);
    }

    public int getExternalInvocationCount() {
        return externalInvocationCount.get();
    }

    public int getActualSettlementCount() {
        return actualSettlementCount.get();
    }

    public BigDecimal getSettledAmount(String idempotencyKey) {
        return settledAmounts.get(idempotencyKey);
    }

    public Map<String, Object> executeRefundOrAction(String idempotencyKey, String actionType, BigDecimal amount) {
        externalInvocationCount.incrementAndGet();

        int failLeft = remainingInjectedFailures.get();
        if (failLeft > 0 && remainingInjectedFailures.decrementAndGet() >= 0) {
            throw new IllegalStateException("Mock downstream 500 timeout simulated for idempotencyKey=" + idempotencyKey);
        }

        String txNo = processedTx.computeIfAbsent(idempotencyKey, key -> {
            actualSettlementCount.incrementAndGet();
            settledAmounts.put(key, amount);
            return "MOCK-" + actionType + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        });

        return Map.of(
                "success", true,
                "idempotencyKey", idempotencyKey,
                "externalTxNo", txNo,
                "amount", settledAmounts.getOrDefault(idempotencyKey, amount)
        );
    }
}
