package com.xhs.aftersales.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xhs.aftersales.agent.AgentOrchestratorService;
import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import com.xhs.aftersales.domain.entity.MockDeliveryRecord;
import com.xhs.aftersales.domain.enums.ActionType;
import com.xhs.aftersales.domain.enums.ExecStatus;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import com.xhs.aftersales.mapper.MockDeliveryRecordMapper;
import com.xhs.aftersales.statemachine.TicketStateMachine;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

@Service
public class ExecutionEngineService {

    private final ApprovalTaskMapper approvalMapper;
    private final ExecutionLedgerMapper ledgerMapper;
    private final AfterSalesTicketMapper ticketMapper;
    private final MockDeliveryRecordMapper deliveryMapper;
    private final MockPaymentService mockPaymentService;
    private final TicketStateMachine stateMachine;
    private final AgentOrchestratorService agentOrchestrator;
    private final AuditLogService auditLogService;
    private final AfterSalesProperties properties;

    public ExecutionEngineService(
            ApprovalTaskMapper approvalMapper,
            ExecutionLedgerMapper ledgerMapper,
            AfterSalesTicketMapper ticketMapper,
            MockDeliveryRecordMapper deliveryMapper,
            MockPaymentService mockPaymentService,
            TicketStateMachine stateMachine,
            AgentOrchestratorService agentOrchestrator,
            AuditLogService auditLogService,
            AfterSalesProperties properties) {
        this.approvalMapper = approvalMapper;
        this.ledgerMapper = ledgerMapper;
        this.ticketMapper = ticketMapper;
        this.deliveryMapper = deliveryMapper;
        this.mockPaymentService = mockPaymentService;
        this.stateMachine = stateMachine;
        this.agentOrchestrator = agentOrchestrator;
        this.auditLogService = auditLogService;
        this.properties = properties;
    }

    public void execute(Long approvalId, Long ledgerId) {
        ApprovalTask task = approvalMapper.selectById(approvalId);
        ExecutionLedger ledger = ledgerMapper.selectById(ledgerId);
        if (task == null || ledger == null) {
            return;
        }
        if (ExecStatus.SUCCESS.name().equals(ledger.getExecStatus())) {
            return;
        }

        ledger.setExecStatus(ExecStatus.PROCESSING.name());
        ledger.setUpdatedAt(LocalDateTime.now());
        ledgerMapper.updateById(ledger);

        Exception lastException = null;
        int retries = 0;

        int maxAttempts = properties.getRetry().getMaxAttempts();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                Map<String, Object> result = mockPaymentService.executeRefundOrAction(
                        ledger.getIdempotencyKey(),
                        ledger.getActionType(),
                        ledger.getAmount()
                );
                String externalTxNo = String.valueOf(result.get("externalTxNo"));

                if (ActionType.REISSUE_DELIVERY.name().equals(ledger.getActionType())) {
                    refreshMockDeliveryRecord(task.getTicketId());
                }

                ledger.setExecStatus(ExecStatus.SUCCESS.name());
                ledger.setExternalTxNo(externalTxNo);
                ledger.setRetryCount(retries);
                ledger.setLastError(null);
                ledger.setUpdatedAt(LocalDateTime.now());
                ledgerMapper.updateById(ledger);

                AfterSalesTicket ticket = ticketMapper.selectById(task.getTicketId());
                if (ticket != null && TicketStatus.EXECUTING.name().equals(ticket.getStatus())) {
                    stateMachine.assertTransition(TicketStatus.EXECUTING, TicketStatus.COMPLETED);
                    ticket.setStatus(TicketStatus.COMPLETED.name());
                    ticket.setUpdatedAt(LocalDateTime.now());
                    ticketMapper.updateById(ticket);
                }

                agentOrchestrator.resumeAfterDecision(task, ledger, true, null);
                auditLogService.record(task.getTicketId(), approvalId, "EXECUTION_SUCCESS",
                        "Idempotent execution succeeded: key=" + ledger.getIdempotencyKey()
                                + ", amount=" + ledger.getAmount() + ", tx=" + externalTxNo, 0);
                return;
            } catch (Exception ex) {
                lastException = ex;
                if (attempt < maxAttempts) {
                    retries++;
                    ledger.setRetryCount(retries);
                    ledger.setLastError(ex.getMessage());
                    ledger.setUpdatedAt(LocalDateTime.now());
                    ledgerMapper.updateById(ledger);
                    sleepBackoff(attempt);
                }
            }
        }

        ledger.setExecStatus(ExecStatus.FAILED.name());
        ledger.setRetryCount(retries);
        ledger.setLastError(lastException != null ? lastException.getMessage() : "Unknown execution error");
        ledger.setUpdatedAt(LocalDateTime.now());
        ledgerMapper.updateById(ledger);

        AfterSalesTicket ticket = ticketMapper.selectById(task.getTicketId());
        if (ticket != null && TicketStatus.EXECUTING.name().equals(ticket.getStatus())) {
            stateMachine.assertTransition(TicketStatus.EXECUTING, TicketStatus.EXECUTION_FAILED);
            ticket.setStatus(TicketStatus.EXECUTION_FAILED.name());
            ticket.setLastReply("下游执行重试 " + maxAttempts + " 次均失败，已转入人工异常工单队列，请勿重复操作。");
            ticket.setUpdatedAt(LocalDateTime.now());
            ticketMapper.updateById(ticket);
        }

        auditLogService.record(task.getTicketId(), approvalId, "EXECUTION_FAILED_ALERT",
                "Execution failed after retries: " + ledger.getLastError(), 0);
    }

    private void refreshMockDeliveryRecord(Long ticketId) {
        AfterSalesTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            return;
        }
        MockDeliveryRecord delivery = deliveryMapper.selectOne(
                new LambdaQueryWrapper<MockDeliveryRecord>().eq(MockDeliveryRecord::getOrderId, ticket.getOrderId())
        );
        if (delivery != null) {
            delivery.setDownloadCount(0);
            delivery.setExtractCode(UUID.randomUUID().toString().substring(0, 4).toUpperCase());
            delivery.setDeliveryStatus("REISSUED");
            delivery.setUpdatedAt(LocalDateTime.now());
            deliveryMapper.updateById(delivery);
        }
    }

    private void sleepBackoff(int attempt) {
        try {
            long delay = properties.getRetry().getBaseBackoffMs() * (1L << (attempt - 1));
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
