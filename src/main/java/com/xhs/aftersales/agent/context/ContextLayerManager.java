package com.xhs.aftersales.agent.context;

import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

@Service
public class ContextLayerManager {

    private final StaticPrefixRegistry staticPrefixRegistry;
    private final DeterministicJsonSerializer serializer;
    private final AfterSalesProperties properties;

    public ContextLayerManager(
            StaticPrefixRegistry staticPrefixRegistry,
            DeterministicJsonSerializer serializer,
            AfterSalesProperties properties) {
        this.staticPrefixRegistry = staticPrefixRegistry;
        this.serializer = serializer;
        this.properties = properties;
    }

    public record PromptRenderBundle(
            String fullPrompt,
            String prefix1To6,
            String prefixHash,
            String layer7Delta,
            String layer8Input,
            int totalBytes,
            int cachedBytes,
            int estimatedTotalTokens,
            int estimatedCachedTokens,
            BigDecimal prefixHitRate,
            boolean compactionTriggered,
            int compactionEpoch,
            int stateVersion
    ) {}

    public LayeredContextState initSession(
            AfterSalesTicket ticket,
            Map<String, Object> orderDetail,
            Map<String, Object> deliveryDetail) {
        LayeredContextState ctx = new LayeredContextState();

        Map<String, Object> env = new TreeMap<>();
        env.put("businessDomain", "xhs_virtual_courseware_after_sales");
        env.put("locale", "zh-CN");
        env.put("orderId", ticket.getOrderId());
        env.put("policyVersion", "v2026.12");
        env.put("timezone", "Asia/Shanghai");
        env.put("userId", ticket.getUserId());
        ctx.setLayer3UserEnv("[LAYER_3_USER_ENV]\n" + serializer.toCanonicalJson(env));

        ctx.setLayer4CompactionSummary("");

        Map<String, Object> snapshot = new TreeMap<>();
        snapshot.put("courseTitle", orderDetail.getOrDefault("courseTitle", ""));
        snapshot.put("deliveryStatus", deliveryDetail.getOrDefault("deliveryStatus", ""));
        snapshot.put("downloadCount", deliveryDetail.getOrDefault("downloadCount", 0));
        snapshot.put("gradeLevel", orderDetail.getOrDefault("gradeLevel", ""));
        snapshot.put("maxDownloads", deliveryDetail.getOrDefault("maxDownloads", 3));
        snapshot.put("orderId", ticket.getOrderId());
        snapshot.put("paidAmount", orderDetail.getOrDefault("paidAmount", "0"));
        snapshot.put("ticketId", ticket.getTicketId());
        ctx.setLayer5InitialSnapshot("[LAYER_5_INITIAL_SNAPSHOT]\n" + serializer.toCanonicalJson(snapshot));

        Map<String, Object> initialState = new TreeMap<>();
        initialState.put("approvalStatus", "NONE");
        initialState.put("deliveryStatus", deliveryDetail.getOrDefault("deliveryStatus", ""));
        initialState.put("downloadCount", deliveryDetail.getOrDefault("downloadCount", 0));
        initialState.put("orderId", ticket.getOrderId());
        initialState.put("ticketStatus", ticket.getStatus());
        ctx.setLastCommittedState(initialState);
        ctx.setStateVersion(0);
        ctx.setCompactionEpoch(0);
        return ctx;
    }

    public Map<String, Object> summarizeToolResult(String toolName, Object rawResult) {
        String canonical = serializer.toCanonicalJson(rawResult);
        int maxChars = properties.getContext().getMaxToolResultChars();
        boolean truncated = canonical.length() > maxChars;
        String summaryText = truncated
                ? canonical.substring(0, maxChars) + "...(truncated)"
                : canonical;
        Map<String, Object> summary = new TreeMap<>();
        summary.put("digest", serializer.sha256Hex(canonical).substring(0, 12));
        summary.put("summary", summaryText);
        summary.put("tool", toolName);
        summary.put("truncated", truncated);
        return summary;
    }

    public String computeStateDelta(
            LayeredContextState ctx,
            Map<String, Object> currentState,
            int targetStateVersion) {
        Map<String, Object> prevNormalized = toNormalizedMap(ctx.getLastCommittedState());
        Map<String, Object> currNormalized = toNormalizedMap(currentState);

        TreeMap<String, Object> changes = new TreeMap<>();
        for (Map.Entry<String, Object> entry : currNormalized.entrySet()) {
            String key = entry.getKey();
            Object prevVal = prevNormalized.get(key);
            Object currVal = entry.getValue();
            if (!Objects.equals(prevVal, currVal)) {
                TreeMap<String, Object> diff = new TreeMap<>();
                diff.put("from", prevVal);
                diff.put("to", currVal);
                changes.put(key, diff);
            }
        }
        for (String oldKey : prevNormalized.keySet()) {
            if (!currNormalized.containsKey(oldKey)) {
                TreeMap<String, Object> diff = new TreeMap<>();
                diff.put("from", prevNormalized.get(oldKey));
                diff.put("to", null);
                changes.put(oldKey, diff);
            }
        }

        if (targetStateVersion <= ctx.getStateVersion() && changes.isEmpty()) {
            TreeMap<String, Object> noop = new TreeMap<>();
            noop.put("delta", "NO_STATE_CHANGE");
            noop.put("stateVersion", ctx.getStateVersion());
            return serializer.toCanonicalJson(noop);
        }

        TreeMap<String, Object> deltaPayload = new TreeMap<>();
        deltaPayload.put("changes", changes);
        deltaPayload.put("stateVersion", targetStateVersion);
        return serializer.toCanonicalJson(deltaPayload);
    }

    public PromptRenderBundle buildTurnPrompt(
            LayeredContextState ctx,
            Map<String, Object> currentState,
            int targetStateVersion,
            String layer8Input) {
        boolean compacted = false;
        if (ctx.getLayer6AppendOnlyHistory().size() >= properties.getContext().getCompactionThresholdRounds()) {
            compactHistory(ctx);
            compacted = true;
        }

        String layer4Block = ctx.getLayer4CompactionSummary() == null || ctx.getLayer4CompactionSummary().isBlank()
                ? "[LAYER_4_COMPACTION_SUMMARY]\nNONE\n"
                : "[LAYER_4_COMPACTION_SUMMARY]\n" + ctx.getLayer4CompactionSummary() + "\n";

        StringBuilder layer6Builder = new StringBuilder("[LAYER_6_APPEND_ONLY_HISTORY]\n");
        for (String turnEntry : ctx.getLayer6AppendOnlyHistory()) {
            layer6Builder.append(turnEntry).append("\n");
        }

        String prefix1To6 = staticPrefixRegistry.getStaticPrefix1To2()
                + ctx.getLayer3UserEnv() + "\n"
                + layer4Block
                + ctx.getLayer5InitialSnapshot() + "\n"
                + layer6Builder;

        String deltaJson = computeStateDelta(ctx, currentState, targetStateVersion);
        String layer7Block = "[LAYER_7_STATE_DELTA]\n" + deltaJson + "\n";
        String safeInput = layer8Input == null ? "" : layer8Input;
        String layer8Block = "[LAYER_8_USER_INPUT]\n" + safeInput + "\n";

        String fullPrompt = prefix1To6 + layer7Block + layer8Block;
        int totalBytes = serializer.utf8Bytes(fullPrompt);
        int sessionLcpBytes = serializer.longestCommonPrefixBytes(ctx.getLastRenderedPrompt(), fullPrompt);

        int cachedBytes;
        boolean wasWarmed = staticPrefixRegistry.markAndCheckWarmed();
        if (sessionLcpBytes > 0) {
            cachedBytes = sessionLcpBytes;
        } else if (wasWarmed) {
            cachedBytes = Math.min(staticPrefixRegistry.getStaticPrefixBytes(), totalBytes);
        } else {
            cachedBytes = 0;
        }

        BigDecimal hitRate = totalBytes == 0
                ? BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP)
                : BigDecimal.valueOf((double) cachedBytes / totalBytes).setScale(4, RoundingMode.HALF_UP);

        return new PromptRenderBundle(
                fullPrompt,
                prefix1To6,
                serializer.sha256Hex(prefix1To6),
                deltaJson,
                safeInput,
                totalBytes,
                cachedBytes,
                serializer.estimateTokens(totalBytes),
                serializer.estimateTokens(cachedBytes),
                hitRate,
                compacted,
                ctx.getCompactionEpoch(),
                targetStateVersion
        );
    }

    public void commitTurn(
            LayeredContextState ctx,
            PromptRenderBundle bundle,
            List<Map<String, Object>> toolSummaries,
            String assistantReply,
            Map<String, Object> newState,
            int newStateVersion) {
        TreeMap<String, Object> turnRecord = new TreeMap<>();
        turnRecord.put("assistantReply", assistantReply == null ? "" : assistantReply);
        turnRecord.put("layer7Delta", bundle.layer7Delta());
        turnRecord.put("layer8Input", bundle.layer8Input());
        turnRecord.put("stateVersion", newStateVersion);
        turnRecord.put("toolSummaries", serializer.normalize(toolSummaries));
        turnRecord.put("turnIndex", ctx.getLayer6AppendOnlyHistory().size() + 1);

        ctx.getLayer6AppendOnlyHistory().add(serializer.toCanonicalJson(turnRecord));
        ctx.setLastCommittedState(toNormalizedMap(newState));
        ctx.setStateVersion(newStateVersion);
        ctx.setLastRenderedPrompt(bundle.fullPrompt());
        ctx.setLastPrefixHash(bundle.prefixHash());
    }

    public String serializeContext(LayeredContextState ctx) {
        return serializer.toCanonicalJson(ctx);
    }

    public LayeredContextState deserializeContext(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        return serializer.fromJson(json, LayeredContextState.class);
    }

    private void compactHistory(LayeredContextState ctx) {
        int nextEpoch = ctx.getCompactionEpoch() + 1;
        List<String> oldTurns = ctx.getLayer6AppendOnlyHistory();
        String mergedDigest = serializer.sha256Hex(String.join("\n", oldTurns)).substring(0, 12);

        TreeMap<String, Object> summary = new TreeMap<>();
        summary.put("compactedTurns", oldTurns.size());
        summary.put("epoch", nextEpoch);
        summary.put("historyDigest", mergedDigest);
        summary.put("lastCommittedState", toNormalizedMap(ctx.getLastCommittedState()));
        summary.put("previousSummary", ctx.getLayer4CompactionSummary() == null ? "" : ctx.getLayer4CompactionSummary());

        ctx.setCompactionEpoch(nextEpoch);
        ctx.setLayer4CompactionSummary(serializer.toCanonicalJson(summary));
        ctx.getLayer6AppendOnlyHistory().clear();
        // Reset lastRenderedPrompt because compaction intentionally starts a clean new prefix epoch
        ctx.setLastRenderedPrompt("");
    }

    @SuppressWarnings("unchecked")
    private TreeMap<String, Object> toNormalizedMap(Map<String, Object> raw) {
        Object normalized = serializer.normalize(raw == null ? Map.of() : raw);
        if (normalized instanceof TreeMap<?, ?> tm) {
            return (TreeMap<String, Object>) tm;
        }
        return new TreeMap<>();
    }
}
