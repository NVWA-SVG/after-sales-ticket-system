package com.xhs.aftersales.infra.mq;

public interface AsyncTaskQueuePort {
    void publishExecutionTask(Long approvalId, Long ledgerId);
    void scheduleApprovalTimeout(Long approvalId, long delaySeconds);
}
