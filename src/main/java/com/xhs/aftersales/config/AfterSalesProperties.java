package com.xhs.aftersales.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.math.BigDecimal;

@Validated
@ConfigurationProperties(prefix = "app")
public class AfterSalesProperties {

    @Valid
    private Agent agent = new Agent();
    @Valid
    private Context context = new Context();
    @Valid
    private Approval approval = new Approval();
    @Valid
    private Retry retry = new Retry();
    @Valid
    private Security security = new Security();
    @Valid
    private Text2Sql text2sql = new Text2Sql();

    public Agent getAgent() { return agent; }
    public void setAgent(Agent agent) { this.agent = agent; }
    public Context getContext() { return context; }
    public void setContext(Context context) { this.context = context; }
    public Approval getApproval() { return approval; }
    public void setApproval(Approval approval) { this.approval = approval; }
    public Retry getRetry() { return retry; }
    public void setRetry(Retry retry) { this.retry = retry; }
    public Security getSecurity() { return security; }
    public void setSecurity(Security security) { this.security = security; }
    public Text2Sql getText2sql() { return text2sql; }
    public void setText2sql(Text2Sql text2sql) { this.text2sql = text2sql; }

    public static class Agent {
        private boolean llmEnabled = false;
        @Min(1)
        private int maxReasoningRounds = 4;
        @DecimalMin("0.01")
        private BigDecimal maxCouponAmount = new BigDecimal("50.00");
        private boolean refundHardLimitEnabled = true;

        public boolean isLlmEnabled() { return llmEnabled; }
        public void setLlmEnabled(boolean llmEnabled) { this.llmEnabled = llmEnabled; }
        public int getMaxReasoningRounds() { return maxReasoningRounds; }
        public void setMaxReasoningRounds(int maxReasoningRounds) { this.maxReasoningRounds = maxReasoningRounds; }
        public BigDecimal getMaxCouponAmount() { return maxCouponAmount; }
        public void setMaxCouponAmount(BigDecimal maxCouponAmount) { this.maxCouponAmount = maxCouponAmount; }
        public boolean isRefundHardLimitEnabled() { return refundHardLimitEnabled; }
        public void setRefundHardLimitEnabled(boolean refundHardLimitEnabled) { this.refundHardLimitEnabled = refundHardLimitEnabled; }
    }

    public static class Context {
        @Min(1)
        private int compactionThresholdRounds = 6;
        @Min(20)
        private int maxToolResultChars = 100;

        public int getCompactionThresholdRounds() { return compactionThresholdRounds; }
        public void setCompactionThresholdRounds(int compactionThresholdRounds) { this.compactionThresholdRounds = compactionThresholdRounds; }
        public int getMaxToolResultChars() { return maxToolResultChars; }
        public void setMaxToolResultChars(int maxToolResultChars) { this.maxToolResultChars = maxToolResultChars; }
    }

    public static class Approval {
        @Min(1)
        private long expireSeconds = 86400;
        @Min(1000)
        private long timeoutScanFixedDelayMs = 30000;

        public long getExpireSeconds() { return expireSeconds; }
        public void setExpireSeconds(long expireSeconds) { this.expireSeconds = expireSeconds; }
        public long getTimeoutScanFixedDelayMs() { return timeoutScanFixedDelayMs; }
        public void setTimeoutScanFixedDelayMs(long timeoutScanFixedDelayMs) { this.timeoutScanFixedDelayMs = timeoutScanFixedDelayMs; }
    }

    public static class Retry {
        @Min(1)
        private int maxAttempts = 3;
        @Min(10)
        private long baseBackoffMs = 150;
        @Min(5)
        private long stuckThresholdSeconds = 60;
        @Min(1000)
        private long stuckScanFixedDelayMs = 30000;

        public int getMaxAttempts() { return maxAttempts; }
        public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }
        public long getBaseBackoffMs() { return baseBackoffMs; }
        public void setBaseBackoffMs(long baseBackoffMs) { this.baseBackoffMs = baseBackoffMs; }
        public long getStuckThresholdSeconds() { return stuckThresholdSeconds; }
        public void setStuckThresholdSeconds(long stuckThresholdSeconds) { this.stuckThresholdSeconds = stuckThresholdSeconds; }
        public long getStuckScanFixedDelayMs() { return stuckScanFixedDelayMs; }
        public void setStuckScanFixedDelayMs(long stuckScanFixedDelayMs) { this.stuckScanFixedDelayMs = stuckScanFixedDelayMs; }
    }

    public static class Security {
        private boolean jwtEnabled = true;
        @NotBlank
        private String jwtSecret = "xhs-aftersales-jwt-secret-key-2026-prod-min32chars";
        @Min(60)
        private long jwtExpireSeconds = 7200;

        public boolean isJwtEnabled() { return jwtEnabled; }
        public void setJwtEnabled(boolean jwtEnabled) { this.jwtEnabled = jwtEnabled; }
        public String getJwtSecret() { return jwtSecret; }
        public void setJwtSecret(String jwtSecret) { this.jwtSecret = jwtSecret; }
        public long getJwtExpireSeconds() { return jwtExpireSeconds; }
        public void setJwtExpireSeconds(long jwtExpireSeconds) { this.jwtExpireSeconds = jwtExpireSeconds; }
    }

    public static class Text2Sql {
        @Min(1)
        private int maxRows = 100;
        @Min(1)
        private int queryTimeoutSeconds = 5;

        public int getMaxRows() { return maxRows; }
        public void setMaxRows(int maxRows) { this.maxRows = maxRows; }
        public int getQueryTimeoutSeconds() { return queryTimeoutSeconds; }
        public void setQueryTimeoutSeconds(int queryTimeoutSeconds) { this.queryTimeoutSeconds = queryTimeoutSeconds; }
    }
}
