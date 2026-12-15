package com.xhs.aftersales.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xhs.aftersales.agent.context.ContextLayerManager;
import com.xhs.aftersales.agent.context.LayeredContextState;
import com.xhs.aftersales.agent.context.StaticPrefixRegistry;
import com.xhs.aftersales.agent.interceptor.HighRiskToolInterceptor;
import com.xhs.aftersales.agent.tools.HighRiskActionTools;
import com.xhs.aftersales.agent.tools.HighRiskInvocationContext;
import com.xhs.aftersales.agent.tools.ReadOnlyAfterSalesTools;
import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.AgentCheckpoint;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import com.xhs.aftersales.domain.enums.ActionType;
import com.xhs.aftersales.domain.enums.ApprovalStatus;
import com.xhs.aftersales.domain.enums.CheckpointStatus;
import com.xhs.aftersales.domain.enums.ExecStatus;
import com.xhs.aftersales.domain.enums.IntentType;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.AgentCheckpointMapper;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import com.xhs.aftersales.service.AuditLogService;
import com.xhs.aftersales.service.SseHubService;
import com.xhs.aftersales.statemachine.TicketStateMachine;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AgentOrchestratorService {

    private static final Pattern AMOUNT_PATTERN = Pattern.compile("(\\d+(?:\\.\\d{1,2})?)\\s*元?");

    private final ReadOnlyAfterSalesTools readOnlyTools;
    private final HighRiskActionTools highRiskActionTools;
    private final ContextLayerManager contextLayerManager;
    private final StaticPrefixRegistry staticPrefixRegistry;
    private final AfterSalesTicketMapper ticketMapper;
    private final AgentCheckpointMapper checkpointMapper;
    private final ExecutionLedgerMapper ledgerMapper;
    private final TicketStateMachine stateMachine;
    private final SseHubService sseHub;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final ChatClient.Builder chatClientBuilder;
    private final AfterSalesProperties properties;

    public AgentOrchestratorService(
            ReadOnlyAfterSalesTools readOnlyTools,
            HighRiskActionTools highRiskActionTools,
            ContextLayerManager contextLayerManager,
            StaticPrefixRegistry staticPrefixRegistry,
            AfterSalesTicketMapper ticketMapper,
            AgentCheckpointMapper checkpointMapper,
            ExecutionLedgerMapper ledgerMapper,
            TicketStateMachine stateMachine,
            SseHubService sseHub,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            ObjectProvider<ChatClient.Builder> chatClientBuilderProvider,
            AfterSalesProperties properties) {
        this.readOnlyTools = readOnlyTools;
        this.highRiskActionTools = highRiskActionTools;
        this.contextLayerManager = contextLayerManager;
        this.staticPrefixRegistry = staticPrefixRegistry;
        this.ticketMapper = ticketMapper;
        this.checkpointMapper = checkpointMapper;
        this.ledgerMapper = ledgerMapper;
        this.stateMachine = stateMachine;
        this.sseHub = sseHub;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.chatClientBuilder = chatClientBuilderProvider.getIfAvailable();
        this.properties = properties;
    }

    public record AgentHandleResult(
            Long ticketId,
            String status,
            String intentType,
            String reply,
            Long approvalId,
            boolean securityBlocked,
            BigDecimal prefixHitRate,
            Integer cachedPromptBytes,
            Integer totalPromptBytes,
            Integer compactionEpoch,
            Integer stateVersion,
            String prefixHash
    ) {}

    public AgentHandleResult handleUserMessage(Long ticketId, String userMessage, long customExpireSeconds) {
        long start = System.currentTimeMillis();
        AfterSalesTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw new IllegalArgumentException("Ticket not found: " + ticketId);
        }

        TicketStatus current = TicketStatus.valueOf(ticket.getStatus());
        if (current == TicketStatus.CREATED) {
            stateMachine.assertTransition(current, TicketStatus.AGENT_ANALYZING);
            ticket.setStatus(TicketStatus.AGENT_ANALYZING.name());
            ticket.setUpdatedAt(LocalDateTime.now());
            ticketMapper.updateById(ticket);
        } else if (current == TicketStatus.COMPLETED) {
            Long settledCount = ledgerMapper.selectCount(
                    new LambdaQueryWrapper<ExecutionLedger>()
                            .eq(ExecutionLedger::getTicketId, ticketId)
                            .eq(ExecutionLedger::getExecStatus, ExecStatus.SUCCESS.name())
            );
            if (settledCount != null && settledCount > 0) {
                throw new IllegalStateException("工单已完成资金/交付终局结算，不可重开继续提问");
            }
            stateMachine.assertTransition(current, TicketStatus.AGENT_ANALYZING);
            ticket.setStatus(TicketStatus.AGENT_ANALYZING.name());
            ticket.setUpdatedAt(LocalDateTime.now());
            ticketMapper.updateById(ticket);
        } else if (current != TicketStatus.AGENT_ANALYZING) {
            throw new IllegalStateException("Ticket is not ready for agent analysis: " + current);
        }

        sseHub.pushStep(ticketId, "START", "正在理解售后诉求并装载八层上下文前缀...");

        Map<String, Object> orderDetail = readOnlyTools.getOrderDetail(ticket.getOrderId());
        sseHub.pushStep(ticketId, "TOOL_LOW", "已调用 getOrderDetail(" + ticket.getOrderId() + ")");

        Map<String, Object> deliveryDetail = readOnlyTools.getDeliveryStatus(ticket.getOrderId());
        sseHub.pushStep(ticketId, "TOOL_LOW", "已调用 getDeliveryStatus(" + ticket.getOrderId() + ")");

        List<Map<String, Object>> policies = readOnlyTools.searchAfterSalesPolicy(userMessage);
        sseHub.pushStep(ticketId, "TOOL_LOW", "已检索售后规则库 searchAfterSalesPolicy，命中 " + policies.size() + " 条规则");

        AgentCheckpoint latestCheckpoint = findLatestCheckpoint(ticketId);
        LayeredContextState layeredContext = latestCheckpoint != null
                ? contextLayerManager.deserializeContext(latestCheckpoint.getContextLayersJson())
                : null;
        List<Map<String, Object>> messages = latestCheckpoint != null
                ? parseMessages(latestCheckpoint.getMessagesJson())
                : new ArrayList<>();

        if (layeredContext == null) {
            layeredContext = contextLayerManager.initSession(ticket, orderDetail, deliveryDetail);
            messages.add(Map.of("role", "system", "content", staticPrefixRegistry.getLayer1Text()));
        }

        int nextStateVersion = layeredContext.getStateVersion() + 1;
        Map<String, Object> turnInputState = buildStateMap(ticket, deliveryDetail, "NONE", null, null);
        ContextLayerManager.PromptRenderBundle renderBundle = contextLayerManager.buildTurnPrompt(
                layeredContext,
                turnInputState,
                nextStateVersion,
                userMessage
        );

        pushKvCacheMetricEvent(ticketId, renderBundle);

        List<Map<String, Object>> toolSummaries = List.of(
                contextLayerManager.summarizeToolResult("getOrderDetail", orderDetail),
                contextLayerManager.summarizeToolResult("getDeliveryStatus", deliveryDetail),
                contextLayerManager.summarizeToolResult("searchAfterSalesPolicy", policies)
        );

        messages.add(Map.of("role", "user", "content", userMessage));
        messages.add(Map.of("role", "tool", "toolName", "getOrderDetail", "result", toolSummaries.get(0)));
        messages.add(Map.of("role", "tool", "toolName", "getDeliveryStatus", "result", toolSummaries.get(1)));
        messages.add(Map.of("role", "tool", "toolName", "searchAfterSalesPolicy", "result", toolSummaries.get(2)));

        String evidenceSummary = buildEvidenceSummary(orderDetail, deliveryDetail, policies, userMessage);

        if (isHighRiskIntent(userMessage)) {
            ActionType actionType = classifyHighRiskAction(userMessage);
            String toolName = switch (actionType) {
                case REFUND -> "submitRefund";
                case REISSUE_COUPON -> "reissueCoupon";
                case REISSUE_DELIVERY -> "reissueDeliveryLink";
            };
            Map<String, Object> proposedParams = buildProposedParams(actionType, userMessage, orderDetail);

            sseHub.pushStep(ticketId, "TOOL_HIGH", "Agent 拟调用高危工具 " + toolName + "，正在经过安全拦截器...");

            Map<String, Object> pendingState = buildStateMap(
                    ticket.getOrderId(),
                    TicketStatus.PENDING_APPROVAL.name(),
                    deliveryDetail,
                    ApprovalStatus.PENDING.name(),
                    proposedParams.get("amount"),
                    null
            );

            HighRiskInvocationContext invocationCtx = new HighRiskInvocationContext(
                    ticket, actionType, toolName, proposedParams, evidenceSummary, messages,
                    layeredContext, renderBundle, toolSummaries, pendingState, nextStateVersion, customExpireSeconds
            );
            HighRiskToolInterceptor.InterceptResult intercept = switch (actionType) {
                case REFUND -> highRiskActionTools.submitRefund(invocationCtx);
                case REISSUE_COUPON -> highRiskActionTools.reissueCoupon(invocationCtx);
                case REISSUE_DELIVERY -> highRiskActionTools.reissueDeliveryLink(invocationCtx);
            };

            long latency = System.currentTimeMillis() - start;
            if (intercept.blockedBySecurity()) {
                String blockReply = "安全风控拦截：" + intercept.blockReason() + "。系统已拒绝本次越权操作，如有疑问请按实付金额范围重新提交合法售后诉求。";
                Map<String, Object> blockedState = buildStateMap(ticket, deliveryDetail, "SECURITY_BLOCKED", null, null);
                contextLayerManager.commitTurn(layeredContext, renderBundle, toolSummaries, blockReply, blockedState, nextStateVersion);
                persistConsultCheckpoint(ticketId, messages, layeredContext, renderBundle, nextStateVersion);

                sseHub.push(ticketId, "security_blocked", Map.of(
                        "ticketId", ticketId,
                        "reason", intercept.blockReason(),
                        "reply", blockReply
                ));
                auditLogService.record(ticketId, null, "AGENT_SECURITY_BLOCK", blockReply, latency);
                return new AgentHandleResult(
                        ticketId, ticket.getStatus(), ticket.getIntentType(), blockReply, null, true,
                        renderBundle.prefixHitRate(), renderBundle.cachedBytes(), renderBundle.totalBytes(),
                        renderBundle.compactionEpoch(), nextStateVersion, renderBundle.prefixHash()
                );
            }

            AfterSalesTicket updatedTicket = ticketMapper.selectById(ticketId);
            sseHub.push(ticketId, "suspended", Map.of(
                    "ticketId", ticketId,
                    "approvalId", intercept.approvalId(),
                    "status", updatedTicket.getStatus(),
                    "reply", updatedTicket.getLastReply(),
                    "prefixHitRate", renderBundle.prefixHitRate(),
                    "cachedPromptBytes", renderBundle.cachedBytes(),
                    "totalPromptBytes", renderBundle.totalBytes()
            ));
            auditLogService.record(ticketId, intercept.approvalId(), "AGENT_SUSPENDED",
                    "Agent suspended for HITL approval; prefixHitRate=" + renderBundle.prefixHitRate()
                            + ", cachedBytes=" + renderBundle.cachedBytes() + "/" + renderBundle.totalBytes(),
                    latency);
            return new AgentHandleResult(
                    ticketId,
                    updatedTicket.getStatus(),
                    updatedTicket.getIntentType(),
                    updatedTicket.getLastReply(),
                    intercept.approvalId(),
                    false,
                    renderBundle.prefixHitRate(),
                    renderBundle.cachedBytes(),
                    renderBundle.totalBytes(),
                    renderBundle.compactionEpoch(),
                    nextStateVersion,
                    renderBundle.prefixHash()
            );
        }

        // Pure consultation path -> COMPLETED directly
        String reply = generateConsultReply(renderBundle.fullPrompt(), userMessage, orderDetail, deliveryDetail, policies);
        stateMachine.assertTransition(TicketStatus.AGENT_ANALYZING, TicketStatus.COMPLETED);
        ticket.setStatus(TicketStatus.COMPLETED.name());
        ticket.setIntentType(IntentType.CONSULT.name());
        ticket.setLastReply(reply);
        ticket.setUpdatedAt(LocalDateTime.now());
        ticketMapper.updateById(ticket);

        messages.add(Map.of("role", "assistant", "content", reply));
        Map<String, Object> completedState = buildStateMap(ticket, deliveryDetail, "NONE", null, null);
        contextLayerManager.commitTurn(layeredContext, renderBundle, toolSummaries, reply, completedState, nextStateVersion);
        persistConsultCheckpoint(ticketId, messages, layeredContext, renderBundle, nextStateVersion);

        long latency = System.currentTimeMillis() - start;
        auditLogService.record(ticketId, null, "AGENT_CONSULT_COMPLETED",
                reply + " [prefixHitRate=" + renderBundle.prefixHitRate()
                        + ", cachedBytes=" + renderBundle.cachedBytes() + "/" + renderBundle.totalBytes() + "]",
                latency);
        sseHub.pushTypewriter(ticketId, reply);
        sseHub.push(ticketId, "completed", Map.of(
                "ticketId", ticketId,
                "status", TicketStatus.COMPLETED.name(),
                "reply", reply,
                "prefixHitRate", renderBundle.prefixHitRate(),
                "cachedPromptBytes", renderBundle.cachedBytes(),
                "totalPromptBytes", renderBundle.totalBytes(),
                "compactionEpoch", renderBundle.compactionEpoch(),
                "stateVersion", nextStateVersion
        ));
        sseHub.complete(ticketId);

        return new AgentHandleResult(
                ticketId,
                TicketStatus.COMPLETED.name(),
                IntentType.CONSULT.name(),
                reply,
                null,
                false,
                renderBundle.prefixHitRate(),
                renderBundle.cachedBytes(),
                renderBundle.totalBytes(),
                renderBundle.compactionEpoch(),
                nextStateVersion,
                renderBundle.prefixHash()
        );
    }

    public String resumeAfterDecision(
            ApprovalTask task,
            ExecutionLedger ledger,
            boolean approved,
            String rejectReason) {

        AgentCheckpoint checkpoint = checkpointMapper.selectById(task.getCheckpointId());
        if (checkpoint == null) {
            throw new IllegalStateException("Checkpoint not found for approval " + task.getApprovalId());
        }

        List<Map<String, Object>> messages = parseMessages(checkpoint.getMessagesJson());
        Map<String, Object> finalParams = parseMap(task.getFinalParamsJson());

        Map<String, Object> toolResult = new LinkedHashMap<>();
        toolResult.put("approved", approved);
        toolResult.put("actionType", task.getActionType());
        toolResult.put("finalParams", finalParams);
        if (approved && ledger != null) {
            toolResult.put("execStatus", ledger.getExecStatus());
            toolResult.put("amount", ledger.getAmount());
            toolResult.put("externalTxNo", ledger.getExternalTxNo());
        } else {
            toolResult.put("rejectReason", rejectReason);
        }

        LayeredContextState layeredContext = contextLayerManager.deserializeContext(checkpoint.getContextLayersJson());
        ContextLayerManager.PromptRenderBundle resumeBundle = null;
        int resumeStateVersion = checkpoint.getStateVersion() != null ? checkpoint.getStateVersion() + 1 : 1;

        if (layeredContext != null) {
            String targetTicketStatus = approved ? TicketStatus.COMPLETED.name() : TicketStatus.REJECTED.name();
            String approvalStatus = approved ? ApprovalStatus.APPROVED.name() : ApprovalStatus.REJECTED.name();
            Object amountVal = approved && ledger != null ? ledger.getAmount() : finalParams.get("amount");
            String txOrReason = approved && ledger != null ? ledger.getExternalTxNo() : rejectReason;

            Map<String, Object> resumeState = new TreeMap<>(layeredContext.getLastCommittedState());
            resumeState.put("approvalStatus", approvalStatus);
            resumeState.put("finalAmount", amountVal);
            resumeState.put("resolutionRef", txOrReason);
            resumeState.put("ticketStatus", targetTicketStatus);

            String toolResponseInput = "HITL_RESUME_TOOL_RESPONSE:" + toJson(toolResult);
            resumeBundle = contextLayerManager.buildTurnPrompt(
                    layeredContext,
                    resumeState,
                    resumeStateVersion,
                    toolResponseInput
            );
            pushKvCacheMetricEvent(task.getTicketId(), resumeBundle);
        }

        messages.add(Map.of(
                "role", "tool_response",
                "toolCallId", checkpoint.getPendingToolCallId() == null ? "call_resume" : checkpoint.getPendingToolCallId(),
                "toolName", checkpoint.getPendingToolName() == null ? task.getActionType() : checkpoint.getPendingToolName(),
                "result", toolResult
        ));

        String finalReply = composeFinalReply(task, ledger, approved, rejectReason, finalParams);
        messages.add(Map.of("role", "assistant", "content", finalReply));

        if (layeredContext != null && resumeBundle != null) {
            Map<String, Object> resumeCommittedState = new TreeMap<>(layeredContext.getLastCommittedState());
            resumeCommittedState.put("approvalStatus", approved ? ApprovalStatus.APPROVED.name() : ApprovalStatus.REJECTED.name());
            resumeCommittedState.put("finalAmount", approved && ledger != null ? ledger.getAmount() : finalParams.get("amount"));
            resumeCommittedState.put("resolutionRef", approved && ledger != null ? ledger.getExternalTxNo() : rejectReason);
            resumeCommittedState.put("ticketStatus", approved ? TicketStatus.COMPLETED.name() : TicketStatus.REJECTED.name());

            contextLayerManager.commitTurn(
                    layeredContext,
                    resumeBundle,
                    List.of(contextLayerManager.summarizeToolResult("hitlDecisionCallback", toolResult)),
                    finalReply,
                    resumeCommittedState,
                    resumeStateVersion
            );

            checkpoint.setContextLayersJson(contextLayerManager.serializeContext(layeredContext));
            checkpoint.setPrefixHash(resumeBundle.prefixHash());
            checkpoint.setStateVersion(resumeStateVersion);
            checkpoint.setCompactionEpoch(resumeBundle.compactionEpoch());
            checkpoint.setCachedPrefixRatio(resumeBundle.prefixHitRate());
            checkpoint.setTotalPromptBytes(resumeBundle.totalBytes());
            checkpoint.setCachedPromptBytes(resumeBundle.cachedBytes());
        }

        checkpoint.setMessagesJson(toJson(messages));
        checkpoint.setStatus(CheckpointStatus.RESUMED.name());
        checkpoint.setUpdatedAt(LocalDateTime.now());
        checkpointMapper.updateById(checkpoint);

        AfterSalesTicket ticket = ticketMapper.selectById(task.getTicketId());
        if (ticket != null) {
            ticket.setLastReply(finalReply);
            ticket.setUpdatedAt(LocalDateTime.now());
            ticketMapper.updateById(ticket);
        }

        String cacheAudit = resumeBundle != null
                ? " [resumePrefixHitRate=" + resumeBundle.prefixHitRate()
                + ", cachedBytes=" + resumeBundle.cachedBytes() + "/" + resumeBundle.totalBytes() + "]"
                : "";
        auditLogService.record(task.getTicketId(), task.getApprovalId(), "AGENT_RESUMED", finalReply + cacheAudit, 0);

        Map<String, Object> resumedPayload = new LinkedHashMap<>();
        resumedPayload.put("ticketId", task.getTicketId());
        resumedPayload.put("approvalId", task.getApprovalId());
        resumedPayload.put("approved", approved);
        resumedPayload.put("reply", finalReply);
        if (resumeBundle != null) {
            resumedPayload.put("prefixHitRate", resumeBundle.prefixHitRate());
            resumedPayload.put("cachedPromptBytes", resumeBundle.cachedBytes());
            resumedPayload.put("totalPromptBytes", resumeBundle.totalBytes());
            resumedPayload.put("stateVersion", resumeStateVersion);
        }
        sseHub.pushTypewriter(task.getTicketId(), finalReply);
        sseHub.push(task.getTicketId(), "resumed", resumedPayload);
        sseHub.complete(task.getTicketId());
        return finalReply;
    }

    private AgentCheckpoint findLatestCheckpoint(Long ticketId) {
        return checkpointMapper.selectOne(
                new LambdaQueryWrapper<AgentCheckpoint>()
                        .eq(AgentCheckpoint::getTicketId, ticketId)
                        .orderByDesc(AgentCheckpoint::getCheckpointId)
                        .last("LIMIT 1")
        );
    }

    private void persistConsultCheckpoint(
            Long ticketId,
            List<Map<String, Object>> messages,
            LayeredContextState layeredContext,
            ContextLayerManager.PromptRenderBundle bundle,
            int stateVersion) {
        AgentCheckpoint cp = new AgentCheckpoint();
        cp.setTicketId(ticketId);
        cp.setThreadId("thread-ticket-" + ticketId);
        cp.setMessagesJson(toJson(messages));
        cp.setContextLayersJson(contextLayerManager.serializeContext(layeredContext));
        cp.setPrefixHash(bundle.prefixHash());
        cp.setStateVersion(stateVersion);
        cp.setCompactionEpoch(bundle.compactionEpoch());
        cp.setCachedPrefixRatio(bundle.prefixHitRate());
        cp.setTotalPromptBytes(bundle.totalBytes());
        cp.setCachedPromptBytes(bundle.cachedBytes());
        cp.setStatus(CheckpointStatus.RESUMED.name());
        cp.setCreatedAt(LocalDateTime.now());
        cp.setUpdatedAt(LocalDateTime.now());
        checkpointMapper.insert(cp);
    }

    private void pushKvCacheMetricEvent(Long ticketId, ContextLayerManager.PromptRenderBundle bundle) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("staticPrefixHash", staticPrefixRegistry.getStaticPrefixHash().substring(0, 12));
        payload.put("prefixHash", bundle.prefixHash().substring(0, 12));
        payload.put("prefixHitRate", bundle.prefixHitRate());
        payload.put("cachedPromptBytes", bundle.cachedBytes());
        payload.put("totalPromptBytes", bundle.totalBytes());
        payload.put("estimatedCachedTokens", bundle.estimatedCachedTokens());
        payload.put("estimatedTotalTokens", bundle.estimatedTotalTokens());
        payload.put("compactionTriggered", bundle.compactionTriggered());
        payload.put("compactionEpoch", bundle.compactionEpoch());
        payload.put("stateVersion", bundle.stateVersion());
        payload.put("layer7Delta", bundle.layer7Delta());
        sseHub.push(ticketId, "kv_cache", payload);
    }

    private Map<String, Object> buildStateMap(
            AfterSalesTicket ticket,
            Map<String, Object> deliveryDetail,
            String approvalStatus,
            Object finalAmount,
            String resolutionRef) {
        return buildStateMap(ticket.getOrderId(), ticket.getStatus(), deliveryDetail, approvalStatus, finalAmount, resolutionRef);
    }

    private Map<String, Object> buildStateMap(
            String orderId,
            String ticketStatus,
            Map<String, Object> deliveryDetail,
            String approvalStatus,
            Object finalAmount,
            String resolutionRef) {
        TreeMap<String, Object> state = new TreeMap<>();
        state.put("approvalStatus", approvalStatus);
        state.put("deliveryStatus", deliveryDetail.getOrDefault("deliveryStatus", ""));
        state.put("downloadCount", deliveryDetail.getOrDefault("downloadCount", 0));
        state.put("orderId", orderId);
        state.put("ticketStatus", ticketStatus);
        if (finalAmount != null) {
            state.put("finalAmount", finalAmount);
        }
        if (resolutionRef != null) {
            state.put("resolutionRef", resolutionRef);
        }
        return state;
    }

    private String composeFinalReply(
            ApprovalTask task,
            ExecutionLedger ledger,
            boolean approved,
            String rejectReason,
            Map<String, Object> finalParams) {
        if (!approved) {
            return "很抱歉，您的售后申请未通过主管审核（审批单 #" + task.getApprovalId()
                    + "）。驳回原因：" + rejectReason + "。如有补充说明，欢迎继续反馈，我们会为您人工复核。";
        }

        ActionType actionType = ActionType.valueOf(task.getActionType());
        return switch (actionType) {
            case REFUND -> {
                BigDecimal actualAmount = ledger != null ? ledger.getAmount()
                        : new BigDecimal(String.valueOf(finalParams.getOrDefault("amount", "0.00")));
                String txNo = ledger != null ? ledger.getExternalTxNo() : "TX-LOCAL";
                yield "您好！售后主管已审批通过您的退款申请，实际退款金额为 " + actualAmount.toPlainString()
                        + " 元，已原路打款成功（交易流水号：" + txNo + "），请注意查收。";
            }
            case REISSUE_COUPON -> {
                BigDecimal actualAmount = ledger != null ? ledger.getAmount()
                        : new BigDecimal(String.valueOf(finalParams.getOrDefault("amount", "0.00")));
                String txNo = ledger != null ? ledger.getExternalTxNo() : "CPN-LOCAL";
                yield "您好！已为您审批通过并补发 " + actualAmount.toPlainString()
                        + " 元店铺无门槛优惠券（券流水号：" + txNo + "），下次购买全年级课件包可直接抵扣。";
            }
            case REISSUE_DELIVERY -> {
                Object targetGrade = finalParams.getOrDefault("targetGrade", "同主题适配版本");
                String txNo = ledger != null ? ledger.getExternalTxNo() : "DLV-LOCAL";
                yield "您好！已为您审批通过网盘交付包补发/换发申请（目标版本：" + targetGrade
                        + "，交付流水号：" + txNo + "），新网盘链接已重置下载次数并同步发送至您的订单消息。";
            }
        };
    }

    private String generateConsultReply(
            String layeredFullPrompt,
            String userMessage,
            Map<String, Object> orderDetail,
            Map<String, Object> deliveryDetail,
            List<Map<String, Object>> policies) {
        if (properties.getAgent().isLlmEnabled() && chatClientBuilder != null) {
            try {
                ChatClient client = chatClientBuilder.build();
                String llmText = client.prompt().user(layeredFullPrompt).call().content();
                if (llmText != null && !llmText.isBlank()) {
                    return llmText;
                }
            } catch (Exception ignored) {
                // Fallback to deterministic response if external LLM is unreachable
            }
        }
        return "您好！已为您核查订单【" + orderDetail.get("courseTitle") + "】（实付 "
                + orderDetail.get("paidAmount") + " 元）。当前网盘状态为 "
                + deliveryDetail.get("deliveryStatus") + "，提取码：" + deliveryDetail.get("extractCode")
                + "，已下载 " + deliveryDetail.get("downloadCount") + "/" + deliveryDetail.get("maxDownloads")
                + " 次，网盘链接：" + deliveryDetail.get("netdiskUrl") + "。如需换年级、重发链接或退款请直接告诉我。";
    }

    private boolean isHighRiskIntent(String msg) {
        if (msg == null) {
            return false;
        }
        String lower = msg.toLowerCase();
        return lower.contains("退款") || lower.contains("退钱") || lower.contains("退货")
                || lower.contains("优惠券") || lower.contains("补券") || lower.contains("补偿")
                || lower.contains("重发") || lower.contains("补发") || lower.contains("换年级")
                || lower.contains("买错") || lower.contains("失效") || lower.contains("refund");
    }

    private ActionType classifyHighRiskAction(String msg) {
        String lower = msg.toLowerCase();
        if (lower.contains("退款") || lower.contains("退钱") || lower.contains("退货") || lower.contains("refund")) {
            return ActionType.REFUND;
        }
        if (lower.contains("优惠券") || lower.contains("补券") || lower.contains("补偿")) {
            return ActionType.REISSUE_COUPON;
        }
        return ActionType.REISSUE_DELIVERY;
    }

    private Map<String, Object> buildProposedParams(ActionType actionType, String msg, Map<String, Object> orderDetail) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("orderId", orderDetail.get("orderId"));
        params.put("userId", orderDetail.get("userId"));
        params.put("reason", msg);

        BigDecimal paidAmount = orderDetail.get("paidAmount") instanceof BigDecimal bd
                ? bd
                : new BigDecimal(String.valueOf(orderDetail.getOrDefault("paidAmount", "0.00")));

        if (actionType == ActionType.REFUND) {
            BigDecimal extracted = extractAmount(msg);
            params.put("amount", extracted != null ? extracted : paidAmount);
        } else if (actionType == ActionType.REISSUE_COUPON) {
            BigDecimal extracted = extractAmount(msg);
            params.put("amount", extracted != null ? extracted : new BigDecimal("10.00"));
        } else {
            params.put("amount", BigDecimal.ZERO);
            params.put("targetGrade", detectGrade(msg, String.valueOf(orderDetail.getOrDefault("gradeLevel", "适配年级"))));
        }
        return params;
    }

    private BigDecimal extractAmount(String msg) {
        Matcher matcher = AMOUNT_PATTERN.matcher(msg);
        BigDecimal maxFound = null;
        while (matcher.find()) {
            String num = matcher.group(1);
            if (num.length() <= 8) {
                BigDecimal val = new BigDecimal(num);
                if (maxFound == null || val.compareTo(maxFound) > 0) {
                    maxFound = val;
                }
            }
        }
        return maxFound;
    }

    private String detectGrade(String msg, String fallback) {
        for (String grade : List.of("一年级", "二年级", "三年级", "四年级", "五年级", "六年级", "初一", "初二", "初三")) {
            if (msg.contains(grade)) {
                return grade;
            }
        }
        return fallback;
    }

    private String buildEvidenceSummary(
            Map<String, Object> orderDetail,
            Map<String, Object> deliveryDetail,
            List<Map<String, Object>> policies,
            String userMessage) {
        String policyTitle = policies.isEmpty() ? "默认规则" : String.valueOf(policies.get(0).get("title"));
        return "课件：" + orderDetail.get("courseTitle")
                + " | 实付：" + orderDetail.get("paidAmount") + "元"
                + " | 网盘状态：" + deliveryDetail.get("deliveryStatus")
                + "（下载 " + deliveryDetail.get("downloadCount") + "/" + deliveryDetail.get("maxDownloads") + " 次）"
                + " | 命中规则：" + policyTitle
                + " | 用户诉求：" + userMessage;
    }

    private List<Map<String, Object>> parseMessages(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private Map<String, Object> parseMap(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }
}
