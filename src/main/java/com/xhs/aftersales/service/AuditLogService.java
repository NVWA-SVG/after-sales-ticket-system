package com.xhs.aftersales.service;

import com.xhs.aftersales.domain.entity.AuditLog;
import com.xhs.aftersales.mapper.AuditLogMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
public class AuditLogService {

    private final AuditLogMapper auditLogMapper;

    public AuditLogService(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    public void record(Long ticketId, Long approvalId, String eventType, String detail, long latencyMs) {
        AuditLog log = new AuditLog();
        log.setTicketId(ticketId);
        log.setApprovalId(approvalId);
        log.setEventType(eventType);
        log.setDetail(detail);
        log.setLatencyMs(latencyMs);
        log.setCreatedAt(LocalDateTime.now());
        auditLogMapper.insert(log);
    }
}
