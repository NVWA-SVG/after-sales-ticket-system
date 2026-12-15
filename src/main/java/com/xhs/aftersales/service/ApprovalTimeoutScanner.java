package com.xhs.aftersales.service;

import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.enums.ApprovalStatus;
import com.xhs.aftersales.infra.lock.DistributedLockPort;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class ApprovalTimeoutScanner {

    private static final Logger log = LoggerFactory.getLogger(ApprovalTimeoutScanner.class);
    private static final String SCAN_LOCK_KEY = "approval:timeout:scan";

    private final ApprovalTaskMapper approvalMapper;
    private final ApprovalExpirationHandler expirationHandler;
    private final DistributedLockPort lockPort;

    public ApprovalTimeoutScanner(
            ApprovalTaskMapper approvalMapper,
            ApprovalExpirationHandler expirationHandler,
            DistributedLockPort lockPort) {
        this.approvalMapper = approvalMapper;
        this.expirationHandler = expirationHandler;
        this.lockPort = lockPort;
    }

    @Scheduled(fixedDelayString = "${app.approval.timeout-scan-fixed-delay-ms:30000}")
    public int scanAndExpireOverdueApprovals() {
        if (!lockPort.tryLock(SCAN_LOCK_KEY, 0, 10_000)) {
            return 0;
        }
        try {
            List<ApprovalTask> overdue = approvalMapper.selectExpiredPendingApprovals(
                    ApprovalStatus.PENDING.name(), LocalDateTime.now(), 50
            );
            int expiredCount = 0;
            for (ApprovalTask task : overdue) {
                if (expirationHandler.expireApprovalIfPending(task.getApprovalId())) {
                    expiredCount++;
                }
            }
            if (expiredCount > 0) {
                log.info("Scheduled scanner expired {} overdue approval tasks", expiredCount);
            }
            return expiredCount;
        } finally {
            lockPort.unlock(SCAN_LOCK_KEY);
        }
    }
}
