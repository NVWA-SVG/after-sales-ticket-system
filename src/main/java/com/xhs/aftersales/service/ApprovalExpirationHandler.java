package com.xhs.aftersales.service;

import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.enums.ApprovalStatus;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import com.xhs.aftersales.statemachine.TicketStateMachine;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Map;

@Service
public class ApprovalExpirationHandler {

    private final ApprovalTaskMapper approvalMapper;
    private final AfterSalesTicketMapper ticketMapper;
    private final TicketStateMachine stateMachine;
    private final AuditLogService auditLogService;
    private final SseHubService sseHub;

    public ApprovalExpirationHandler(
            ApprovalTaskMapper approvalMapper,
            AfterSalesTicketMapper ticketMapper,
            TicketStateMachine stateMachine,
            AuditLogService auditLogService,
            SseHubService sseHub) {
        this.approvalMapper = approvalMapper;
        this.ticketMapper = ticketMapper;
        this.stateMachine = stateMachine;
        this.auditLogService = auditLogService;
        this.sseHub = sseHub;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean expireApprovalIfPending(Long approvalId) {
        ApprovalTask task = approvalMapper.selectById(approvalId);
        if (task == null || !ApprovalStatus.PENDING.name().equals(task.getStatus())) {
            return false;
        }
        if (task.getExpireTime().isAfter(LocalDateTime.now())) {
            return false;
        }

        task.setStatus(ApprovalStatus.EXPIRED.name());
        task.setUpdatedAt(LocalDateTime.now());
        int updated = approvalMapper.updateById(task);
        if (updated == 0) {
            return false;
        }

        AfterSalesTicket ticket = ticketMapper.selectById(task.getTicketId());
        if (ticket != null && TicketStatus.PENDING_APPROVAL.name().equals(ticket.getStatus())) {
            stateMachine.assertTransition(TicketStatus.PENDING_APPROVAL, TicketStatus.EXPIRED);
            ticket.setStatus(TicketStatus.EXPIRED.name());
            ticket.setLastReply("审批单 #" + approvalId + " 已超时未处理，系统已自动关闭并升级人工值守告警。");
            ticket.setUpdatedAt(LocalDateTime.now());
            ticketMapper.updateById(ticket);

            sseHub.push(ticket.getTicketId(), "expired", Map.of(
                    "ticketId", ticket.getTicketId(),
                    "approvalId", approvalId,
                    "status", TicketStatus.EXPIRED.name(),
                    "reply", ticket.getLastReply()
            ));
            sseHub.complete(ticket.getTicketId());
        }

        auditLogService.record(task.getTicketId(), approvalId, "APPROVAL_EXPIRED",
                "Approval expired automatically after timeout", 0);
        return true;
    }
}
