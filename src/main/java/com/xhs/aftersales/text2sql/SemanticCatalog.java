package com.xhs.aftersales.text2sql;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class SemanticCatalog {

    public record FieldMeta(String column, String label, String type) {}

    public record EntityMeta(
            String logicalName,
            String tableName,
            String alias,
            String chineseName,
            String ownerDotPath,
            boolean supervisorOnly,
            Map<String, FieldMeta> fields
    ) {}

    public record JoinEdge(String fromEntity, String toEntity, String joinType, String onClause) {}

    private final Map<String, EntityMeta> entities = new LinkedHashMap<>();
    private final Map<String, List<JoinEdge>> adjacency = new LinkedHashMap<>();
    private final Set<String> allowedPhysicalTables;

    public SemanticCatalog() {
        registerEntity("order", "mock_course_order", "o", "课件订单", "order.userId", false, Map.of(
                "orderId", new FieldMeta("order_id", "订单号", "VARCHAR"),
                "userId", new FieldMeta("user_id", "买家ID", "BIGINT"),
                "courseTitle", new FieldMeta("course_title", "课件名称", "VARCHAR"),
                "gradeLevel", new FieldMeta("grade_level", "年级", "VARCHAR"),
                "paidAmount", new FieldMeta("paid_amount", "实付金额", "DECIMAL"),
                "orderStatus", new FieldMeta("order_status", "订单状态", "VARCHAR"),
                "createdAt", new FieldMeta("created_at", "下单时间", "DATETIME")
        ));

        registerEntity("delivery", "mock_delivery_record", "d", "网盘交付记录", "delivery.order.userId", false, Map.of(
                "deliveryId", new FieldMeta("delivery_id", "交付ID", "BIGINT"),
                "orderId", new FieldMeta("order_id", "订单号", "VARCHAR"),
                "netdiskUrl", new FieldMeta("netdisk_url", "网盘链接", "VARCHAR"),
                "extractCode", new FieldMeta("extract_code", "提取码", "VARCHAR"),
                "downloadCount", new FieldMeta("download_count", "下载次数", "INT"),
                "maxDownloads", new FieldMeta("max_downloads", "最大下载次数", "INT"),
                "deliveryStatus", new FieldMeta("delivery_status", "网盘状态", "VARCHAR")
        ));

        registerEntity("ticket", "after_sales_ticket", "t", "售后工单", "ticket.userId", false, Map.of(
                "ticketId", new FieldMeta("ticket_id", "工单ID", "BIGINT"),
                "userId", new FieldMeta("user_id", "买家ID", "BIGINT"),
                "orderId", new FieldMeta("order_id", "订单号", "VARCHAR"),
                "status", new FieldMeta("status", "工单状态", "VARCHAR"),
                "intentType", new FieldMeta("intent_type", "意图类型", "VARCHAR"),
                "lastReply", new FieldMeta("last_reply", "最新回复", "TEXT"),
                "createdAt", new FieldMeta("created_at", "创建时间", "DATETIME")
        ));

        registerEntity("approval", "approval_task", "a", "人工审批单", "approval.ticket.userId", false, Map.of(
                "approvalId", new FieldMeta("approval_id", "审批ID", "BIGINT"),
                "ticketId", new FieldMeta("ticket_id", "工单ID", "BIGINT"),
                "actionType", new FieldMeta("action_type", "审批动作", "VARCHAR"),
                "status", new FieldMeta("status", "审批状态", "VARCHAR"),
                "approverId", new FieldMeta("approver_id", "审批人ID", "BIGINT"),
                "rejectReason", new FieldMeta("reject_reason", "驳回原因", "VARCHAR"),
                "expireTime", new FieldMeta("expire_time", "过期时间", "DATETIME"),
                "createdAt", new FieldMeta("created_at", "创建时间", "DATETIME")
        ));

        registerEntity("ledger", "execution_ledger", "l", "幂等资金流水", "ledger.ticket.userId", false, Map.of(
                "id", new FieldMeta("id", "流水ID", "BIGINT"),
                "idempotencyKey", new FieldMeta("idempotency_key", "幂等键", "VARCHAR"),
                "ticketId", new FieldMeta("ticket_id", "工单ID", "BIGINT"),
                "approvalId", new FieldMeta("approval_id", "审批ID", "BIGINT"),
                "actionType", new FieldMeta("action_type", "动作类型", "VARCHAR"),
                "amount", new FieldMeta("amount", "执行金额", "DECIMAL"),
                "execStatus", new FieldMeta("exec_status", "执行状态", "VARCHAR"),
                "externalTxNo", new FieldMeta("external_tx_no", "外部流水号", "VARCHAR"),
                "retryCount", new FieldMeta("retry_count", "重试次数", "INT"),
                "createdAt", new FieldMeta("created_at", "创建时间", "DATETIME")
        ));

        registerEntity("audit", "audit_log", "au", "安全与审计日志", null, true, Map.of(
                "id", new FieldMeta("id", "日志ID", "BIGINT"),
                "ticketId", new FieldMeta("ticket_id", "工单ID", "BIGINT"),
                "approvalId", new FieldMeta("approval_id", "审批ID", "BIGINT"),
                "eventType", new FieldMeta("event_type", "事件类型", "VARCHAR"),
                "detail", new FieldMeta("detail", "详情", "TEXT"),
                "latencyMs", new FieldMeta("latency_ms", "耗时ms", "BIGINT"),
                "createdAt", new FieldMeta("created_at", "时间", "DATETIME")
        ));

        registerEdge("order", "delivery", "LEFT JOIN", "o.order_id = d.order_id");
        registerEdge("delivery", "order", "LEFT JOIN", "d.order_id = o.order_id");
        registerEdge("ticket", "order", "LEFT JOIN", "t.order_id = o.order_id");
        registerEdge("ticket", "approval", "LEFT JOIN", "t.ticket_id = a.ticket_id");
        registerEdge("ticket", "ledger", "LEFT JOIN", "t.ticket_id = l.ticket_id");
        registerEdge("approval", "ticket", "LEFT JOIN", "a.ticket_id = t.ticket_id");
        registerEdge("approval", "ledger", "LEFT JOIN", "a.approval_id = l.approval_id");
        registerEdge("ledger", "approval", "LEFT JOIN", "l.approval_id = a.approval_id");
        registerEdge("ledger", "ticket", "LEFT JOIN", "l.ticket_id = t.ticket_id");
        registerEdge("audit", "ticket", "LEFT JOIN", "au.ticket_id = t.ticket_id");

        Set<String> tables = new LinkedHashSet<>();
        entities.values().forEach(e -> tables.add(e.tableName()));
        this.allowedPhysicalTables = Collections.unmodifiableSet(tables);
    }

    private void registerEntity(
            String logicalName,
            String tableName,
            String alias,
            String chineseName,
            String ownerDotPath,
            boolean supervisorOnly,
            Map<String, FieldMeta> fields) {
        entities.put(logicalName, new EntityMeta(
                logicalName, tableName, alias, chineseName, ownerDotPath, supervisorOnly, new LinkedHashMap<>(fields)
        ));
        adjacency.put(logicalName, new ArrayList<>());
    }

    private void registerEdge(String from, String to, String joinType, String onClause) {
        List<JoinEdge> edges = adjacency.get(from);
        if (edges == null) {
            throw new IllegalStateException("Unknown entity in join edge: " + from);
        }
        edges.add(new JoinEdge(from, to, joinType, onClause));
    }

    public EntityMeta getEntity(String logicalName) {
        EntityMeta meta = entities.get(logicalName);
        if (meta == null) {
            throw new IllegalArgumentException("未注册的语义实体：" + logicalName);
        }
        return meta;
    }

    public JoinEdge findDirectEdge(String fromEntity, String toEntity) {
        List<JoinEdge> edges = adjacency.getOrDefault(fromEntity, List.of());
        for (JoinEdge edge : edges) {
            if (edge.toEntity().equals(toEntity)) {
                return edge;
            }
        }
        throw new IllegalArgumentException("语义模型不支持从 " + fromEntity + " 直接关联到 " + toEntity);
    }

    public Set<String> getAllowedPhysicalTables() {
        return allowedPhysicalTables;
    }

    public Map<String, Object> describeSchema() {
        List<Map<String, Object>> entityList = new ArrayList<>();
        for (EntityMeta e : entities.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("logicalName", e.logicalName());
            item.put("tableName", e.tableName());
            item.put("alias", e.alias());
            item.put("chineseName", e.chineseName());
            item.put("supervisorOnly", e.supervisorOnly());
            item.put("fields", e.fields());
            entityList.add(item);
        }
        List<JoinEdge> edgeList = new ArrayList<>();
        adjacency.values().forEach(edgeList::addAll);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("entities", entityList);
        result.put("joinEdges", edgeList);
        result.put("excludedSensitiveTables", List.of("agent_checkpoint"));
        return result;
    }
}
