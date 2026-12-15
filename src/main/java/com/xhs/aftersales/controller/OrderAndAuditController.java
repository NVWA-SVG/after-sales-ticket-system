package com.xhs.aftersales.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xhs.aftersales.domain.entity.AgentCheckpoint;
import com.xhs.aftersales.domain.entity.AuditLog;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import com.xhs.aftersales.domain.entity.MockCourseOrder;
import com.xhs.aftersales.domain.entity.MockDeliveryRecord;
import com.xhs.aftersales.mapper.AgentCheckpointMapper;
import com.xhs.aftersales.mapper.AuditLogMapper;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import com.xhs.aftersales.mapper.MockCourseOrderMapper;
import com.xhs.aftersales.mapper.MockDeliveryRecordMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class OrderAndAuditController {

    private final MockCourseOrderMapper orderMapper;
    private final MockDeliveryRecordMapper deliveryMapper;
    private final AuditLogMapper auditLogMapper;
    private final ExecutionLedgerMapper ledgerMapper;
    private final AgentCheckpointMapper checkpointMapper;

    public OrderAndAuditController(
            MockCourseOrderMapper orderMapper,
            MockDeliveryRecordMapper deliveryMapper,
            AuditLogMapper auditLogMapper,
            ExecutionLedgerMapper ledgerMapper,
            AgentCheckpointMapper checkpointMapper) {
        this.orderMapper = orderMapper;
        this.deliveryMapper = deliveryMapper;
        this.auditLogMapper = auditLogMapper;
        this.ledgerMapper = ledgerMapper;
        this.checkpointMapper = checkpointMapper;
    }

    @GetMapping("/orders")
    public List<Map<String, Object>> listOrders() {
        List<MockCourseOrder> orders = orderMapper.selectList(
                new LambdaQueryWrapper<MockCourseOrder>().orderByAsc(MockCourseOrder::getOrderId)
        );
        return orders.stream().map(order -> {
            MockDeliveryRecord delivery = deliveryMapper.selectOne(
                    new LambdaQueryWrapper<MockDeliveryRecord>().eq(MockDeliveryRecord::getOrderId, order.getOrderId())
            );
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("order", order);
            item.put("delivery", delivery);
            return item;
        }).toList();
    }

    @GetMapping("/audit/logs")
    public Map<String, Object> auditOverview() {
        List<AuditLog> logs = auditLogMapper.selectList(
                new LambdaQueryWrapper<AuditLog>().orderByDesc(AuditLog::getId).last("LIMIT 50")
        );
        List<ExecutionLedger> ledgers = ledgerMapper.selectList(
                new LambdaQueryWrapper<ExecutionLedger>().orderByDesc(ExecutionLedger::getId).last("LIMIT 30")
        );
        List<AgentCheckpoint> checkpoints = checkpointMapper.selectList(
                new LambdaQueryWrapper<AgentCheckpoint>().orderByDesc(AgentCheckpoint::getCheckpointId).last("LIMIT 30")
        );
        return Map.of("logs", logs, "ledgers", ledgers, "checkpoints", checkpoints);
    }
}
