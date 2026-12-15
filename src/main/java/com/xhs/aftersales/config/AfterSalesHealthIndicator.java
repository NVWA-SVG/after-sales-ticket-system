package com.xhs.aftersales.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.enums.ApprovalStatus;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("afterSales")
public class AfterSalesHealthIndicator implements HealthIndicator {

    private final AfterSalesTicketMapper ticketMapper;
    private final ApprovalTaskMapper approvalMapper;
    private final AfterSalesProperties properties;

    public AfterSalesHealthIndicator(
            AfterSalesTicketMapper ticketMapper,
            ApprovalTaskMapper approvalMapper,
            AfterSalesProperties properties) {
        this.ticketMapper = ticketMapper;
        this.approvalMapper = approvalMapper;
        this.properties = properties;
    }

    @Override
    public Health health() {
        Long totalTickets = ticketMapper.selectCount(null);
        Long pendingApprovals = approvalMapper.selectCount(
                new LambdaQueryWrapper<ApprovalTask>().eq(ApprovalTask::getStatus, ApprovalStatus.PENDING.name())
        );
        return Health.up()
                .withDetail("totalTickets", totalTickets == null ? 0L : totalTickets)
                .withDetail("pendingApprovals", pendingApprovals == null ? 0L : pendingApprovals)
                .withDetail("jwtEnabled", properties.getSecurity().isJwtEnabled())
                .withDetail("maxCouponAmount", properties.getAgent().getMaxCouponAmount())
                .build();
    }
}
