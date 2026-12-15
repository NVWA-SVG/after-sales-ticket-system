package com.xhs.aftersales.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xhs.aftersales.agent.AgentOrchestratorService;
import com.xhs.aftersales.agent.context.ContextLayerManager;
import com.xhs.aftersales.agent.context.LayeredContextState;
import com.xhs.aftersales.agent.context.StaticPrefixRegistry;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.AgentCheckpoint;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import com.xhs.aftersales.domain.entity.MockCourseOrder;
import com.xhs.aftersales.domain.enums.IntentType;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.infra.lock.DistributedLockPort;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.AgentCheckpointMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import com.xhs.aftersales.mapper.MockCourseOrderMapper;
import com.xhs.aftersales.security.ForbiddenException;
import com.xhs.aftersales.security.JwtTokenService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class TicketService {

    private final AfterSalesTicketMapper ticketMapper;
    private final MockCourseOrderMapper orderMapper;
    private final AgentCheckpointMapper checkpointMapper;
    private final ApprovalTaskMapper approvalMapper;
    private final ExecutionLedgerMapper ledgerMapper;
    private final DistributedLockPort lockPort;
    private final AgentOrchestratorService agentOrchestrator;
    private final AuditLogService auditLogService;
    private final ContextLayerManager contextLayerManager;
    private final StaticPrefixRegistry staticPrefixRegistry;
    private final ObjectMapper objectMapper;

    public TicketService(
            AfterSalesTicketMapper ticketMapper,
            MockCourseOrderMapper orderMapper,
            AgentCheckpointMapper checkpointMapper,
            ApprovalTaskMapper approvalMapper,
            ExecutionLedgerMapper ledgerMapper,
            DistributedLockPort lockPort,
            AgentOrchestratorService agentOrchestrator,
            AuditLogService auditLogService,
            ContextLayerManager contextLayerManager,
            StaticPrefixRegistry staticPrefixRegistry,
            ObjectMapper objectMapper) {
        this.ticketMapper = ticketMapper;
        this.orderMapper = orderMapper;
        this.checkpointMapper = checkpointMapper;
        this.approvalMapper = approvalMapper;
        this.ledgerMapper = ledgerMapper;
        this.lockPort = lockPort;
        this.agentOrchestrator = agentOrchestrator;
        this.auditLogService = auditLogService;
        this.contextLayerManager = contextLayerManager;
        this.staticPrefixRegistry = staticPrefixRegistry;
        this.objectMapper = objectMapper;
    }

    public void assertCreateOwnership(Long requestUserId, String orderId, JwtTokenService.JwtPrincipal principal) {
        if (principal == null || "SUPERVISOR".equals(principal.role())) {
            return;
        }
        if (requestUserId != null && !requestUserId.equals(principal.userId())) {
            throw new ForbiddenException("权限不足：禁止代他人创建售后工单");
        }
        MockCourseOrder order = orderMapper.selectById(orderId);
        if (order != null && !order.getUserId().equals(principal.userId())) {
            throw new ForbiddenException("权限不足：订单 " + orderId + " 不属于当前登录用户");
        }
    }

    public void assertTicketOwnership(Long ticketId, JwtTokenService.JwtPrincipal principal) {
        if (principal == null || "SUPERVISOR".equals(principal.role())) {
            return;
        }
        AfterSalesTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw new IllegalArgumentException("工单不存在：" + ticketId);
        }
        if (!ticket.getUserId().equals(principal.userId())) {
            throw new ForbiddenException("权限不足：禁止越权访问或操作他人售后工单");
        }
    }

    public AfterSalesTicket createTicket(Long userId, String orderId) {
        MockCourseOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new IllegalArgumentException("订单不存在：" + orderId);
        }
        if (userId != null && !order.getUserId().equals(userId)) {
            throw new IllegalArgumentException("订单归属校验失败：用户 " + userId + " 无权操作订单 " + orderId);
        }

        String lockKey = "ticket:create:" + orderId;
        if (!lockPort.tryLock(lockKey, 1000, 5000)) {
            throw new IllegalStateException("订单正在创建售后工单，请勿重复提交");
        }
        try {
            AfterSalesTicket existingActive = ticketMapper.selectOne(
                    new LambdaQueryWrapper<AfterSalesTicket>()
                            .eq(AfterSalesTicket::getOrderId, orderId)
                            .in(AfterSalesTicket::getStatus, List.of(
                                    TicketStatus.CREATED.name(),
                                    TicketStatus.AGENT_ANALYZING.name(),
                                    TicketStatus.PENDING_APPROVAL.name(),
                                    TicketStatus.EXECUTING.name()
                            ))
            );
            if (existingActive != null) {
                return existingActive;
            }

            AfterSalesTicket ticket = new AfterSalesTicket();
            ticket.setUserId(order.getUserId());
            ticket.setOrderId(orderId);
            ticket.setStatus(TicketStatus.CREATED.name());
            ticket.setIntentType(IntentType.CONSULT.name());
            ticket.setVersion(0);
            ticket.setCreatedAt(LocalDateTime.now());
            ticket.setUpdatedAt(LocalDateTime.now());
            ticketMapper.insert(ticket);

            auditLogService.record(ticket.getTicketId(), null, "TICKET_CREATED",
                    "Created ticket for order " + orderId, 0);
            return ticket;
        } finally {
            lockPort.unlock(lockKey);
        }
    }

    public List<AfterSalesTicket> listTicketsForPrincipal(JwtTokenService.JwtPrincipal principal, String orderId) {
        LambdaQueryWrapper<AfterSalesTicket> query = new LambdaQueryWrapper<AfterSalesTicket>()
                .orderByDesc(AfterSalesTicket::getTicketId)
                .last("LIMIT 50");
        if (principal != null && !"SUPERVISOR".equals(principal.role())) {
            query.eq(AfterSalesTicket::getUserId, principal.userId());
        }
        if (orderId != null && !orderId.isBlank()) {
            query.eq(AfterSalesTicket::getOrderId, orderId);
        }
        return ticketMapper.selectList(query);
    }

    public AgentOrchestratorService.AgentHandleResult chat(Long ticketId, String message, long customExpireSeconds) {
        return agentOrchestrator.handleUserMessage(ticketId, message, customExpireSeconds);
    }

    public Map<String, Object> getTicketDetail(Long ticketId) {
        AfterSalesTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw new IllegalArgumentException("工单不存在：" + ticketId);
        }
        List<AgentCheckpoint> checkpoints = checkpointMapper.selectList(
                new LambdaQueryWrapper<AgentCheckpoint>()
                        .eq(AgentCheckpoint::getTicketId, ticketId)
                        .orderByDesc(AgentCheckpoint::getCheckpointId)
        );
        List<ApprovalTask> approvals = approvalMapper.selectList(
                new LambdaQueryWrapper<ApprovalTask>()
                        .eq(ApprovalTask::getTicketId, ticketId)
                        .orderByDesc(ApprovalTask::getApprovalId)
        );
        List<ExecutionLedger> ledgers = ledgerMapper.selectList(
                new LambdaQueryWrapper<ExecutionLedger>()
                        .eq(ExecutionLedger::getTicketId, ticketId)
                        .orderByDesc(ExecutionLedger::getId)
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ticket", ticket);
        result.put("checkpoints", checkpoints);
        result.put("approvals", approvals);
        result.put("ledgers", ledgers);
        result.put("messages", extractConversationMessages(ticket, checkpoints));
        result.put("contextMetrics", buildContextMetrics(ticketId, checkpoints));
        return result;
    }

    private List<Map<String, String>> extractConversationMessages(
            AfterSalesTicket ticket,
            List<AgentCheckpoint> checkpoints) {
        List<Map<String, String>> conversation = new ArrayList<>();
        if (checkpoints != null && !checkpoints.isEmpty()) {
            String messagesJson = checkpoints.get(0).getMessagesJson();
            if (messagesJson != null && !messagesJson.isBlank()) {
                try {
                    List<Map<String, Object>> raw = objectMapper.readValue(
                            messagesJson, new TypeReference<>() {});
                    for (Map<String, Object> item : raw) {
                        Object roleObj = item.get("role");
                        Object contentObj = item.get("content");
                        if (roleObj != null && contentObj != null) {
                            String role = String.valueOf(roleObj);
                            String content = String.valueOf(contentObj);
                            if (("user".equals(role) || "assistant".equals(role)) && !content.isBlank()) {
                                conversation.add(Map.of("role", role, "content", content));
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        String lastReply = ticket.getLastReply();
        if (lastReply != null && !lastReply.isBlank()) {
            boolean alreadyEndsWithLastReply = !conversation.isEmpty()
                    && "assistant".equals(conversation.get(conversation.size() - 1).get("role"))
                    && lastReply.equals(conversation.get(conversation.size() - 1).get("content"));
            if (!alreadyEndsWithLastReply) {
                conversation.add(Map.of("role", "assistant", "content", lastReply));
            }
        }
        return conversation;
    }

    public Map<String, Object> getContextMetrics(Long ticketId) {
        AfterSalesTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw new IllegalArgumentException("工单不存在：" + ticketId);
        }
        List<AgentCheckpoint> checkpoints = checkpointMapper.selectList(
                new LambdaQueryWrapper<AgentCheckpoint>()
                        .eq(AgentCheckpoint::getTicketId, ticketId)
                        .orderByDesc(AgentCheckpoint::getCheckpointId)
        );
        return buildContextMetrics(ticketId, checkpoints);
    }

    private Map<String, Object> buildContextMetrics(Long ticketId, List<AgentCheckpoint> checkpoints) {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("ticketId", ticketId);
        metrics.put("staticPrefixHash", staticPrefixRegistry.getStaticPrefixHash());
        metrics.put("staticPrefixBytes", staticPrefixRegistry.getStaticPrefixBytes());

        if (checkpoints == null || checkpoints.isEmpty()) {
            metrics.put("prefixHash", staticPrefixRegistry.getStaticPrefixHash());
            metrics.put("cachedPrefixRatio", BigDecimal.ZERO);
            metrics.put("cachedPromptBytes", 0);
            metrics.put("totalPromptBytes", 0);
            metrics.put("compactionEpoch", 0);
            metrics.put("stateVersion", 0);
            metrics.put("historyTurns", 0);
            metrics.put("layer4SummaryPresent", false);
            return metrics;
        }

        AgentCheckpoint latest = checkpoints.get(0);
        LayeredContextState ctx = contextLayerManager.deserializeContext(latest.getContextLayersJson());
        metrics.put("checkpointId", latest.getCheckpointId());
        metrics.put("prefixHash", latest.getPrefixHash() != null ? latest.getPrefixHash() : "");
        metrics.put("cachedPrefixRatio", latest.getCachedPrefixRatio() != null ? latest.getCachedPrefixRatio() : BigDecimal.ZERO);
        metrics.put("cachedPromptBytes", latest.getCachedPromptBytes() != null ? latest.getCachedPromptBytes() : 0);
        metrics.put("totalPromptBytes", latest.getTotalPromptBytes() != null ? latest.getTotalPromptBytes() : 0);
        metrics.put("compactionEpoch", latest.getCompactionEpoch() != null ? latest.getCompactionEpoch() : 0);
        metrics.put("stateVersion", latest.getStateVersion() != null ? latest.getStateVersion() : 0);
        metrics.put("historyTurns", ctx != null ? ctx.getLayer6AppendOnlyHistory().size() : 0);
        metrics.put("layer4SummaryPresent", ctx != null && ctx.getLayer4CompactionSummary() != null && !ctx.getLayer4CompactionSummary().isBlank());
        metrics.put("layer4CompactionSummary", ctx != null ? ctx.getLayer4CompactionSummary() : "");
        return metrics;
    }
}
