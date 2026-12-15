package com.xhs.aftersales.infra.mq;

import com.xhs.aftersales.service.ApprovalExpirationHandler;
import com.xhs.aftersales.service.ExecutionEngineService;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
@Profile("!docker")
public class LocalAsyncTaskQueueAdapter implements AsyncTaskQueuePort {

    private final ExecutionEngineService executionEngineService;
    private final ApprovalExpirationHandler expirationHandler;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);

    public LocalAsyncTaskQueueAdapter(
            @Lazy ExecutionEngineService executionEngineService,
            @Lazy ApprovalExpirationHandler expirationHandler) {
        this.executionEngineService = executionEngineService;
        this.expirationHandler = expirationHandler;
    }

    @Override
    public void publishExecutionTask(Long approvalId, Long ledgerId) {
        executor.submit(() -> executionEngineService.execute(approvalId, ledgerId));
    }

    @Override
    public void scheduleApprovalTimeout(Long approvalId, long delaySeconds) {
        scheduler.schedule(
                () -> expirationHandler.expireApprovalIfPending(approvalId),
                Math.max(delaySeconds, 1),
                TimeUnit.SECONDS
        );
    }
}
