package com.xhs.aftersales.service;

import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import com.xhs.aftersales.domain.enums.ExecStatus;
import com.xhs.aftersales.infra.lock.DistributedLockPort;
import com.xhs.aftersales.infra.mq.AsyncTaskQueuePort;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class StuckExecutionRecoveryScanner {

    private static final Logger log = LoggerFactory.getLogger(StuckExecutionRecoveryScanner.class);
    private static final String SCAN_LOCK_KEY = "execution:stuck:scan";

    private final ExecutionLedgerMapper ledgerMapper;
    private final DistributedLockPort lockPort;
    private final AsyncTaskQueuePort taskQueuePort;
    private final AuditLogService auditLogService;
    private final AfterSalesProperties properties;

    public StuckExecutionRecoveryScanner(
            ExecutionLedgerMapper ledgerMapper,
            DistributedLockPort lockPort,
            AsyncTaskQueuePort taskQueuePort,
            AuditLogService auditLogService,
            AfterSalesProperties properties) {
        this.ledgerMapper = ledgerMapper;
        this.lockPort = lockPort;
        this.taskQueuePort = taskQueuePort;
        this.auditLogService = auditLogService;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${app.retry.stuck-scan-fixed-delay-ms:30000}")
    public int recoverStuckExecutions() {
        if (!lockPort.tryLock(SCAN_LOCK_KEY, 0, 10_000)) {
            return 0;
        }
        try {
            LocalDateTime cutoff = LocalDateTime.now().minusSeconds(properties.getRetry().getStuckThresholdSeconds());
            List<ExecutionLedger> stuckLedgers = ledgerMapper.selectStuckLedgers(
                    ExecStatus.PROCESSING.name(), cutoff, 50
            );
            int recovered = 0;
            for (ExecutionLedger ledger : stuckLedgers) {
                auditLogService.record(
                        ledger.getTicketId(),
                        ledger.getApprovalId(),
                        "STUCK_EXECUTION_RECOVERED",
                        "Re-dispatching stuck PROCESSING ledger id=" + ledger.getId()
                                + ", key=" + ledger.getIdempotencyKey(),
                        0
                );
                taskQueuePort.publishExecutionTask(ledger.getApprovalId(), ledger.getId());
                recovered++;
            }
            if (recovered > 0) {
                log.info("Recovered {} stuck PROCESSING execution ledgers", recovered);
            }
            return recovered;
        } finally {
            lockPort.unlock(SCAN_LOCK_KEY);
        }
    }
}
