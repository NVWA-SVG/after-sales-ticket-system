package com.xhs.aftersales.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xhs.aftersales.agent.AgentOrchestratorService;
import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import com.xhs.aftersales.domain.entity.MockCourseOrder;
import com.xhs.aftersales.domain.enums.ActionType;
import com.xhs.aftersales.domain.enums.ApprovalStatus;
import com.xhs.aftersales.domain.enums.ExecStatus;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.infra.lock.DistributedLockPort;
import com.xhs.aftersales.infra.mq.AsyncTaskQueuePort;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import com.xhs.aftersales.mapper.MockCourseOrderMapper;
import com.xhs.aftersales.statemachine.TicketStateMachine;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ApprovalService {

    private final ApprovalTaskMapper approvalMapper;
    private final AfterSalesTicketMapper ticketMapper;
    private final MockCourseOrderMapper orderMapper;
    private final ExecutionLedgerMapper ledgerMapper;
    private final DistributedLockPort lockPort;
    private final AsyncTaskQueuePort taskQueuePort;
    private final TicketStateMachine stateMachine;
    private final AgentOrchestratorService agentOrchestrator;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final AfterSalesProperties properties;
    private final TransactionTemplate transactionTemplate;

    public ApprovalService(
            ApprovalTaskMapper approvalMapper,
            AfterSalesTicketMapper ticketMapper,
            MockCourseOrderMapper orderMapper,
            ExecutionLedgerMapper ledgerMapper,
            DistributedLockPort lockPort,
            AsyncTaskQueuePort taskQueuePort,
            TicketStateMachine stateMachine,
            AgentOrchestratorService agentOrchestrator,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            AfterSalesProperties properties,
            TransactionTemplate transactionTemplate) {
        this.approvalMapper = approvalMapper;
        this.ticketMapper = ticketMapper;
        this.orderMapper = orderMapper;
        this.ledgerMapper = ledgerMapper;
        this.lockPort = lockPort;
        this.taskQueuePort = taskQueuePort;
        this.stateMachine = stateMachine;
        this.agentOrchestrator = agentOrchestrator;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate;
    }

    private record ApproveCommitResult(
            Long approvalId,
            Long ticketId,
            String idempotencyKey,
            BigDecimal finalAmount,
            Long ledgerId
    ) {}

    public List<ApprovalTask> listApprovals(String status) {
        LambdaQueryWrapper<ApprovalTask> wrapper = new LambdaQueryWrapper<ApprovalTask>()
                .orderByDesc(ApprovalTask::getApprovalId);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            wrapper.eq(ApprovalTask::getStatus, status);
        }
        return approvalMapper.selectList(wrapper);
    }

    public Map<String, Object> getApprovalDetail(Long approvalId) {
        ApprovalTask task = approvalMapper.selectById(approvalId);
        if (task == null) {
            throw new IllegalArgumentException("审批单不存在：" + approvalId);
        }
        AfterSalesTicket ticket = ticketMapper.selectById(task.getTicketId());
        MockCourseOrder order = ticket != null ? orderMapper.selectById(ticket.getOrderId()) : null;
        ExecutionLedger ledger = ledgerMapper.selectOne(
                new LambdaQueryWrapper<ExecutionLedger>().eq(ExecutionLedger::getApprovalId, approvalId)
        );
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("approval", task);
        detail.put("ticket", ticket);
        detail.put("order", order);
        detail.put("ledger", ledger);
        return detail;
    }

    public Map<String, Object> approve(Long approvalId, Long approverId, Map<String, Object> overrideParams) {
        String lockKey = "approval:lock:" + approvalId;
        if (!lockPort.tryLock(lockKey, 0, 10_000)) {
            throw new IllegalStateException("审批单正在被其他主管处理（分布式锁防重拦截）");
        }
        ApproveCommitResult committed;
        try {
            // Lock wraps TransactionTemplate: transaction commits completely before releasing lock
            committed = transactionTemplate.execute(status -> {
                ApprovalTask task = approvalMapper.selectById(approvalId);
                if (task == null) {
                    throw new IllegalArgumentException("审批单不存在：" + approvalId);
                }
                if (!ApprovalStatus.PENDING.name().equals(task.getStatus())) {
                    throw new IllegalStateException("审批单状态已变更，当前为 " + task.getStatus() + "，禁止重复审批");
                }
                if (task.getExpireTime().isBefore(LocalDateTime.now())) {
                    throw new IllegalStateException("审批单已过期，无法通过");
                }

                AfterSalesTicket ticket = ticketMapper.selectById(task.getTicketId());
                if (ticket == null) {
                    throw new IllegalStateException("关联工单不存在：" + task.getTicketId());
                }
                stateMachine.assertTransition(TicketStatus.valueOf(ticket.getStatus()), TicketStatus.EXECUTING);

                Map<String, Object> finalParams = mergeParams(task.getProposedParamsJson(), overrideParams);
                MockCourseOrder order = orderMapper.selectById(ticket.getOrderId());
                BigDecimal finalAmount = validateFinalAmount(ActionType.valueOf(task.getActionType()), finalParams, order);

                task.setFinalParamsJson(toJson(finalParams));
                task.setStatus(ApprovalStatus.APPROVED.name());
                task.setApproverId(approverId != null ? approverId : 9001L);
                task.setUpdatedAt(LocalDateTime.now());
                if (approvalMapper.updateById(task) == 0) {
                    throw new IllegalStateException("并发乐观锁冲突：审批单已被他人修改");
                }

                ticket.setStatus(TicketStatus.EXECUTING.name());
                ticket.setUpdatedAt(LocalDateTime.now());
                if (ticketMapper.updateById(ticket) == 0) {
                    throw new IllegalStateException("并发乐观锁冲突：工单状态已被修改");
                }

                String idempotencyKey = task.getActionType() + ":" + approvalId;
                ExecutionLedger ledger = new ExecutionLedger();
                ledger.setIdempotencyKey(idempotencyKey);
                ledger.setTicketId(ticket.getTicketId());
                ledger.setApprovalId(approvalId);
                ledger.setActionType(task.getActionType());
                ledger.setAmount(finalAmount);
                ledger.setExecStatus(ExecStatus.INIT.name());
                ledger.setRetryCount(0);
                ledger.setCreatedAt(LocalDateTime.now());
                ledger.setUpdatedAt(LocalDateTime.now());
                ledgerMapper.insert(ledger);

                auditLogService.record(ticket.getTicketId(), approvalId, "APPROVAL_APPROVED",
                        "Approved by " + task.getApproverId() + ", finalParams=" + task.getFinalParamsJson(), 0);

                return new ApproveCommitResult(
                        approvalId,
                        ticket.getTicketId(),
                        idempotencyKey,
                        finalAmount,
                        ledger.getId()
                );
            });
        } finally {
            lockPort.unlock(lockKey);
        }

        if (committed == null) {
            throw new IllegalStateException("审批事务提交失败");
        }
        // Publish async execution only after DB transaction has committed and lock is released
        taskQueuePort.publishExecutionTask(committed.approvalId(), committed.ledgerId());

        return Map.of(
                "approvalId", committed.approvalId(),
                "ticketId", committed.ticketId(),
                "status", ApprovalStatus.APPROVED.name(),
                "idempotencyKey", committed.idempotencyKey(),
                "finalAmount", committed.finalAmount(),
                "ledgerId", committed.ledgerId()
        );
    }

    public Map<String, Object> reject(Long approvalId, Long approverId, String rejectReason) {
        if (rejectReason == null || rejectReason.isBlank()) {
            throw new IllegalArgumentException("驳回原因不能为空");
        }
        String lockKey = "approval:lock:" + approvalId;
        if (!lockPort.tryLock(lockKey, 0, 10_000)) {
            throw new IllegalStateException("审批单正在处理中，请勿重复提交");
        }
        ApprovalTask rejectedTask;
        try {
            rejectedTask = transactionTemplate.execute(status -> {
                ApprovalTask task = approvalMapper.selectById(approvalId);
                if (task == null) {
                    throw new IllegalArgumentException("审批单不存在：" + approvalId);
                }
                if (!ApprovalStatus.PENDING.name().equals(task.getStatus())) {
                    throw new IllegalStateException("审批单当前状态为 " + task.getStatus() + "，不可驳回");
                }

                AfterSalesTicket ticket = ticketMapper.selectById(task.getTicketId());
                if (ticket == null) {
                    throw new IllegalStateException("关联工单不存在：" + task.getTicketId());
                }
                stateMachine.assertTransition(TicketStatus.valueOf(ticket.getStatus()), TicketStatus.REJECTED);

                task.setStatus(ApprovalStatus.REJECTED.name());
                task.setApproverId(approverId != null ? approverId : 9001L);
                task.setRejectReason(rejectReason);
                task.setUpdatedAt(LocalDateTime.now());
                if (approvalMapper.updateById(task) == 0) {
                    throw new IllegalStateException("并发乐观锁冲突");
                }

                ticket.setStatus(TicketStatus.REJECTED.name());
                ticket.setUpdatedAt(LocalDateTime.now());
                if (ticketMapper.updateById(ticket) == 0) {
                    throw new IllegalStateException("并发乐观锁冲突：工单状态已被修改");
                }

                auditLogService.record(ticket.getTicketId(), approvalId, "APPROVAL_REJECTED",
                        "Rejected by " + task.getApproverId() + ", reason=" + rejectReason, 0);
                return task;
            });
        } finally {
            lockPort.unlock(lockKey);
        }

        if (rejectedTask == null) {
            throw new IllegalStateException("驳回事务提交失败");
        }
        // Resume snapshot and push SSE typewriter reply outside DB transaction
        String reply = agentOrchestrator.resumeAfterDecision(rejectedTask, null, false, rejectReason);

        return Map.of(
                "approvalId", approvalId,
                "ticketId", rejectedTask.getTicketId(),
                "status", ApprovalStatus.REJECTED.name(),
                "reply", reply
        );
    }

    private Map<String, Object> mergeParams(String proposedJson, Map<String, Object> overrideParams) {
        Map<String, Object> merged = new LinkedHashMap<>();
        try {
            merged.putAll(objectMapper.readValue(proposedJson, new TypeReference<>() {}));
        } catch (Exception ignored) {
        }
        if (overrideParams != null) {
            merged.putAll(overrideParams);
        }
        return merged;
    }

    private BigDecimal validateFinalAmount(ActionType actionType, Map<String, Object> params, MockCourseOrder order) {
        if (actionType == ActionType.REISSUE_DELIVERY) {
            return BigDecimal.ZERO;
        }
        Object raw = params.get("amount");
        if (raw == null) {
            throw new IllegalArgumentException("缺少金额参数 amount");
        }
        BigDecimal amount = new BigDecimal(String.valueOf(raw));
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("终审金额必须大于 0");
        }
        if (actionType == ActionType.REFUND && order != null && amount.compareTo(order.getPaidAmount()) > 0) {
            throw new IllegalArgumentException("终审退款金额 " + amount + " 元不得超过实付金额 " + order.getPaidAmount() + " 元");
        }
        if (actionType == ActionType.REISSUE_COUPON && amount.compareTo(properties.getAgent().getMaxCouponAmount()) > 0) {
            throw new IllegalArgumentException("优惠券金额不得超过 " + properties.getAgent().getMaxCouponAmount() + " 元");
        }
        return amount;
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }
}
