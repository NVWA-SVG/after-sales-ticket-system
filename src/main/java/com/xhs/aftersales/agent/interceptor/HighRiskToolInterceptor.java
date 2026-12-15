package com.xhs.aftersales.agent.interceptor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xhs.aftersales.agent.context.ContextLayerManager;
import com.xhs.aftersales.agent.context.LayeredContextState;
import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.AgentCheckpoint;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.entity.MockCourseOrder;
import com.xhs.aftersales.domain.enums.ActionType;
import com.xhs.aftersales.domain.enums.ApprovalStatus;
import com.xhs.aftersales.domain.enums.CheckpointStatus;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.infra.mq.AsyncTaskQueuePort;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.AgentCheckpointMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import com.xhs.aftersales.mapper.MockCourseOrderMapper;
import com.xhs.aftersales.service.AuditLogService;
import com.xhs.aftersales.statemachine.TicketStateMachine;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class HighRiskToolInterceptor {

    private final MockCourseOrderMapper orderMapper;
    private final AfterSalesTicketMapper ticketMapper;
    private final AgentCheckpointMapper checkpointMapper;
    private final ApprovalTaskMapper approvalMapper;
    private final TicketStateMachine stateMachine;
    private final AsyncTaskQueuePort taskQueuePort;
    private final AuditLogService auditLogService;
    private final ContextLayerManager contextLayerManager;
    private final ObjectMapper objectMapper;
    private final AfterSalesProperties properties;

    public HighRiskToolInterceptor(
            MockCourseOrderMapper orderMapper,
            AfterSalesTicketMapper ticketMapper,
            AgentCheckpointMapper checkpointMapper,
            ApprovalTaskMapper approvalMapper,
            TicketStateMachine stateMachine,
            AsyncTaskQueuePort taskQueuePort,
            AuditLogService auditLogService,
            ContextLayerManager contextLayerManager,
            ObjectMapper objectMapper,
            AfterSalesProperties properties) {
        this.orderMapper = orderMapper;
        this.ticketMapper = ticketMapper;
        this.checkpointMapper = checkpointMapper;
        this.approvalMapper = approvalMapper;
        this.stateMachine = stateMachine;
        this.taskQueuePort = taskQueuePort;
        this.auditLogService = auditLogService;
        this.contextLayerManager = contextLayerManager;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public record InterceptResult(
            boolean blockedBySecurity,
            String blockReason,
            Long checkpointId,
            Long approvalId,
            String toolCallId
    ) {}

    @Transactional(rollbackFor = Exception.class)
    public InterceptResult interceptAndSuspend(
            AfterSalesTicket ticket,
            ActionType actionType,
            String toolName,
            Map<String, Object> proposedParams,
            String evidenceSummary,
            List<Map<String, Object>> messages,
            LayeredContextState layeredContext,
            ContextLayerManager.PromptRenderBundle renderBundle,
            List<Map<String, Object>> toolSummaries,
            Map<String, Object> pendingStateSnapshot,
            int nextStateVersion,
            long customExpireSeconds) {

        MockCourseOrder order = orderMapper.selectById(ticket.getOrderId());
        if (order == null) {
            throw new IllegalArgumentException("Order not found: " + ticket.getOrderId());
        }

        String violation = validateParamsBoundary(actionType, proposedParams, order);
        if (violation != null) {
            auditLogService.record(ticket.getTicketId(), null, "SECURITY_INTERCEPTED",
                    "Blocked high-risk tool " + toolName + ": " + violation + ", params=" + toJson(proposedParams), 0);
            return new InterceptResult(true, violation, null, null, null);
        }

        TicketStatus currentStatus = TicketStatus.valueOf(ticket.getStatus());
        stateMachine.assertTransition(currentStatus, TicketStatus.PENDING_APPROVAL);

        String toolCallId = "call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String argsJson = toJson(proposedParams);
        String suspendAssistantMsg = "拟申请执行高危操作 " + toolName + "，已触发人工审批拦截。";

        messages.add(Map.of(
                "role", "assistant",
                "toolCallId", toolCallId,
                "toolName", toolName,
                "toolArgs", argsJson,
                "content", suspendAssistantMsg
        ));

        if (layeredContext != null && renderBundle != null) {
            contextLayerManager.commitTurn(
                    layeredContext,
                    renderBundle,
                    toolSummaries,
                    suspendAssistantMsg,
                    pendingStateSnapshot,
                    nextStateVersion
            );
        }

        AgentCheckpoint checkpoint = new AgentCheckpoint();
        checkpoint.setTicketId(ticket.getTicketId());
        checkpoint.setThreadId("thread-ticket-" + ticket.getTicketId());
        checkpoint.setMessagesJson(toJson(messages));
        if (layeredContext != null && renderBundle != null) {
            checkpoint.setContextLayersJson(contextLayerManager.serializeContext(layeredContext));
            checkpoint.setPrefixHash(renderBundle.prefixHash());
            checkpoint.setStateVersion(nextStateVersion);
            checkpoint.setCompactionEpoch(renderBundle.compactionEpoch());
            checkpoint.setCachedPrefixRatio(renderBundle.prefixHitRate());
            checkpoint.setTotalPromptBytes(renderBundle.totalBytes());
            checkpoint.setCachedPromptBytes(renderBundle.cachedBytes());
        }
        checkpoint.setPendingToolCallId(toolCallId);
        checkpoint.setPendingToolName(toolName);
        checkpoint.setPendingToolArgsJson(argsJson);
        checkpoint.setStatus(CheckpointStatus.SUSPENDED.name());
        checkpoint.setCreatedAt(LocalDateTime.now());
        checkpoint.setUpdatedAt(LocalDateTime.now());
        checkpointMapper.insert(checkpoint);

        long effectiveExpire = customExpireSeconds > 0 ? customExpireSeconds : properties.getApproval().getExpireSeconds();
        ApprovalTask task = new ApprovalTask();
        task.setTicketId(ticket.getTicketId());
        task.setCheckpointId(checkpoint.getCheckpointId());
        task.setActionType(actionType.name());
        task.setProposedParamsJson(argsJson);
        task.setFinalParamsJson(argsJson);
        task.setEvidenceSummary(evidenceSummary);
        task.setStatus(ApprovalStatus.PENDING.name());
        task.setExpireTime(LocalDateTime.now().plusSeconds(effectiveExpire));
        task.setVersion(0);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        approvalMapper.insert(task);

        ticket.setStatus(TicketStatus.PENDING_APPROVAL.name());
        ticket.setIntentType(actionType.name());
        ticket.setLastReply("已核查订单与交付状态，您的" + describeAction(actionType) + "申请已提交售后主管审批（审批单 #" + task.getApprovalId() + "）。");
        ticket.setUpdatedAt(LocalDateTime.now());
        int updated = ticketMapper.updateById(ticket);
        if (updated == 0) {
            throw new IllegalStateException("Concurrent ticket update conflict during suspension");
        }

        String cacheNote = renderBundle != null
                ? ", prefixHitRate=" + renderBundle.prefixHitRate() + ", prefixHash=" + renderBundle.prefixHash().substring(0, 12)
                : "";
        auditLogService.record(ticket.getTicketId(), task.getApprovalId(), "TOOL_SUSPENDED",
                "Suspended high-risk tool " + toolName + " with params=" + argsJson + cacheNote, 0);

        final Long approvalId = task.getApprovalId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    taskQueuePort.scheduleApprovalTimeout(approvalId, effectiveExpire);
                }
            });
        } else {
            taskQueuePort.scheduleApprovalTimeout(approvalId, effectiveExpire);
        }

        return new InterceptResult(false, null, checkpoint.getCheckpointId(), approvalId, toolCallId);
    }

    private String validateParamsBoundary(ActionType actionType, Map<String, Object> params, MockCourseOrder order) {
        if (actionType == ActionType.REFUND) {
            BigDecimal amount = parseDecimal(params.get("amount"));
            if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
                return "退款金额必须大于 0";
            }
            if (properties.getAgent().isRefundHardLimitEnabled()
                    && amount.compareTo(order.getPaidAmount()) > 0) {
                return "越权拦截：申请退款金额 " + amount + " 元超过订单实付金额 " + order.getPaidAmount() + " 元";
            }
        } else if (actionType == ActionType.REISSUE_COUPON) {
            BigDecimal amount = parseDecimal(params.get("amount"));
            if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
                return "优惠券金额必须大于 0";
            }
            if (amount.compareTo(properties.getAgent().getMaxCouponAmount()) > 0) {
                return "越权拦截：补发优惠券金额 " + amount + " 元超过上限 " + properties.getAgent().getMaxCouponAmount() + " 元";
            }
        }
        return null;
    }

    private BigDecimal parseDecimal(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(raw));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String describeAction(ActionType actionType) {
        return switch (actionType) {
            case REFUND -> "退款";
            case REISSUE_COUPON -> "补发优惠券";
            case REISSUE_DELIVERY -> "网盘交付包补发/换发";
        };
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON serialization failed", e);
        }
    }
}
