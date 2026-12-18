package com.xhs.aftersales.text2sql;

import com.xhs.aftersales.text2sql.model.DqlQuerySpec;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.AggFunc;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.AlignedFactMetric;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.FilterCondition;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.FilterOp;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.HavingCondition;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.OrderSpec;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.QueryMode;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.SelectField;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class RuleBasedNlqParser implements NaturalLanguageParserPort {

    private static final Pattern DANGEROUS_PATTERN = Pattern.compile(
            "(?i)(;|--|\\/\\*|\\*\\/|\\b(drop|delete|update|insert|alter|truncate|create|replace|grant|revoke|merge|call|exec|execute|outfile)\\b|\\bunion\\s+(all\\s+)?select\\b|agent_checkpoint|information_schema|mysql\\.user|pg_catalog)"
    );

    private static final Pattern LIMIT_PATTERN = Pattern.compile("(?:前|最近|最多)\\s*(\\d+)\\s*(?:条|个|笔)");
    private static final Pattern USER_ID_PATTERN = Pattern.compile("(?:买家|用户)\\s*#?(\\d{3,10})");
    private static final Pattern AMOUNT_GTE_PATTERN = Pattern.compile("(?:大于等于|至少|不少于|>=)\\s*(\\d+(?:\\.\\d+)?)\\s*元?");
    private static final Pattern AMOUNT_GT_PATTERN = Pattern.compile("(?:超过|大于|高于|>)\\s*(\\d+(?:\\.\\d+)?)\\s*元?");
    private static final Pattern COUNT_GTE_PATTERN = Pattern.compile("(?:大于等于|至少|不少于|>=)\\s*(\\d+)\\s*次");
    private static final Pattern COUNT_GT_PATTERN = Pattern.compile("(?:超过|大于|高于|>)\\s*(\\d+)\\s*次");

    private static final List<String> GRADE_NAMES = List.of(
            "小学一年级", "小学二年级", "小学三年级", "小学四年级", "小学五年级", "小学六年级",
            "初中一年级", "小学通用", "一年级", "二年级", "三年级", "四年级", "五年级", "六年级", "初一"
    );

    @Override
    public DqlQuerySpec parse(String rawQuestion) {
        if (rawQuestion == null || rawQuestion.isBlank()) {
            throw new IllegalArgumentException("请输入自然语言查询问题");
        }
        String q = rawQuestion.trim();
        validateNoDangerousInput(q);

        String lower = q.toLowerCase(Locale.ROOT);
        Integer limit = extractLimit(q);
        Long userId = extractUserId(q);
        String grade = extractGrade(q);

        // 1. Multi-fact Dimension Alignment (prevents cartesian JOIN inflation)
        if (q.contains("按年级") && isMultiFactQuestion(q)) {
            return buildGradeDimensionAlignSpec(limit);
        }

        // 2. Grade-grouped refund aggregation (supports WHERE + HAVING separation)
        if (q.contains("按年级") && (q.contains("退款") || q.contains("流水") || q.contains("金额"))) {
            return buildGradeRefundAggSpec(q, limit);
        }

        // 3. Grade-grouped order aggregation
        if (q.contains("按年级") && q.contains("订单")) {
            return buildGradeOrderAggSpec(q, limit);
        }

        // 4. Audit & security logs (supervisor only)
        if (q.contains("审计") || q.contains("安全拦截") || q.contains("风控日志") || q.contains("注入日志") || q.contains("日志")) {
            return buildAuditLogSpec(q, limit);
        }

        // 5. Approval long-path join (approval -> ticket -> order -> delivery / ledger)
        if (q.contains("审批")) {
            return buildApprovalLongPathSpec(q, userId, limit);
        }

        // 6. Ticket aggregation by status
        if ((q.contains("按状态") || q.contains("各状态")) && q.contains("工单")) {
            return buildTicketStatusAggSpec(limit);
        }

        // 7. Ticket detail with order & delivery context
        if (q.contains("工单")) {
            return buildTicketDetailSpec(q, userId, grade, limit);
        }

        // 8. Ledger detail
        if (q.contains("流水") || q.contains("打款") || q.contains("退款")) {
            return buildLedgerDetailSpec(q, limit);
        }

        // 9. Order & delivery detail
        if (q.contains("订单") || q.contains("网盘") || q.contains("下载") || q.contains("课件") || lower.contains("order")) {
            return buildOrderDeliverySpec(q, userId, grade, limit);
        }

        throw new IllegalArgumentException("暂无法将该问题映射到已注册的售后语义模型，请尝试按订单、网盘、工单、审批单、退款流水或审计日志提问。");
    }

    @Override
    public List<Map<String, String>> listExamples() {
        return List.of(
                Map.of(
                        "label", "多事实表按年级对齐",
                        "tag", "按维对齐",
                        "question", "按年级同时统计订单数、工单数和已成功退款总额"
                ),
                Map.of(
                        "label", "分组聚合 + HAVING 过滤",
                        "tag", "聚合过滤",
                        "question", "按年级统计已成功退款总金额，只看总金额超过 20 元的年级"
                ),
                Map.of(
                        "label", "4表长路径外键关联",
                        "tag", "自动JOIN",
                        "question", "列出所有审批单及关联工单状态、课件标题、实付金额和网盘下载次数"
                ),
                Map.of(
                        "label", "已下载退款风险工单",
                        "tag", "风险排查",
                        "question", "查询已下载超过 1 次但申请了退款的工单和订单"
                ),
                Map.of(
                        "label", "网盘超限/失效排查",
                        "tag", "交付排查",
                        "question", "查询下载次数大于等于 2 次的订单和网盘状态"
                ),
                Map.of(
                        "label", "安全审计与注入拦截测试",
                        "tag", "安全拦截",
                        "question", "查询订单; DROP TABLE mock_course_order"
                )
        );
    }

    private void validateNoDangerousInput(String question) {
        Matcher m = DANGEROUS_PATTERN.matcher(question);
        if (m.find()) {
            throw new Text2SqlSecurityException(
                    "安全拦截：检测到高危 SQL 关键字或受保护内部表（" + m.group() + "），Text2SQL 沙盒仅允许只读查询白名单业务表。"
            );
        }
    }

    private boolean isMultiFactQuestion(String q) {
        int factHits = 0;
        if (q.contains("订单数") || q.contains("订单量")) factHits++;
        if (q.contains("工单数") || q.contains("工单量") || q.contains("售后单")) factHits++;
        if (q.contains("退款") || q.contains("流水")) factHits++;
        return factHits >= 2;
    }

    private DqlQuerySpec buildGradeDimensionAlignSpec(Integer limit) {
        List<SelectField> selects = List.of(
                new SelectField("order.gradeLevel", AggFunc.NONE, "grade_level", "年级"),
                new SelectField("order.orderId", AggFunc.COUNT, "order_count", "订单数"),
                new SelectField("ticket.ticketId", AggFunc.COUNT, "ticket_count", "工单数"),
                new SelectField("ledger.amount", AggFunc.SUM, "refund_total", "已成功退款总额")
        );
        List<AlignedFactMetric> facts = List.of(
                new AlignedFactMetric(
                        "order",
                        "order.gradeLevel",
                        "order.orderId",
                        AggFunc.COUNT,
                        "order_count",
                        "订单数",
                        List.of()
                ),
                new AlignedFactMetric(
                        "ticket",
                        "ticket.order.gradeLevel",
                        "ticket.ticketId",
                        AggFunc.COUNT,
                        "ticket_count",
                        "工单数",
                        List.of()
                ),
                new AlignedFactMetric(
                        "ledger",
                        "ledger.ticket.order.gradeLevel",
                        "ledger.amount",
                        AggFunc.SUM,
                        "refund_total",
                        "已成功退款总额",
                        List.of(new FilterCondition("ledger.execStatus", FilterOp.EQ, "SUCCESS"))
                )
        );
        return new DqlQuerySpec(
                QueryMode.DIMENSION_ALIGN,
                "T1_ALIGN_GRADE_MULTI_FACT",
                "按年级维度对齐统计订单数、售后工单数与已成功退款总额（各事实表独立子查询聚合后按年级左连接对齐）",
                "SELECT order.count(orderId) AS 订单数, ticket.count(ticketId) AS 工单数, ledger.sum(amount WHERE execStatus='SUCCESS') AS 已成功退款总额 ON gradeLevel",
                "order",
                "order",
                "gradeLevel",
                "年级",
                selects,
                List.of(),
                List.of("order.gradeLevel"),
                List.of(),
                List.of(new OrderSpec("order_count", true)),
                facts,
                limit
        );
    }

    private DqlQuerySpec buildGradeRefundAggSpec(String q, Integer limit) {
        List<FilterCondition> whereFilters = new ArrayList<>();
        if (q.contains("失败")) {
            whereFilters.add(new FilterCondition("ledger.execStatus", FilterOp.EQ, "FAILED"));
        } else {
            whereFilters.add(new FilterCondition("ledger.execStatus", FilterOp.EQ, "SUCCESS"));
        }
        if (q.contains("退款")) {
            whereFilters.add(new FilterCondition("ledger.actionType", FilterOp.EQ, "REFUND"));
        }

        List<HavingCondition> havingFilters = new ArrayList<>();
        BigDecimal gteAmt = extractDecimal(AMOUNT_GTE_PATTERN, q);
        BigDecimal gtAmt = extractDecimal(AMOUNT_GT_PATTERN, q);
        if (gteAmt != null) {
            havingFilters.add(new HavingCondition(AggFunc.SUM, "ledger.amount", FilterOp.GTE, gteAmt));
        } else if (gtAmt != null) {
            havingFilters.add(new HavingCondition(AggFunc.SUM, "ledger.amount", FilterOp.GT, gtAmt));
        }

        return new DqlQuerySpec(
                QueryMode.STANDARD,
                "T2_AGG_GRADE_REFUND_HAVING",
                "按年级分组统计退款流水笔数与总金额" + (havingFilters.isEmpty() ? "" : "（含聚合后 HAVING 阈值过滤）"),
                "SELECT ledger.ticket.order.gradeLevel, COUNT(ledger.id), SUM(ledger.amount) FROM ledger WHERE ... GROUP BY gradeLevel" + (havingFilters.isEmpty() ? "" : " HAVING SUM(amount) ..."),
                "ledger",
                null,
                null,
                null,
                List.of(
                        new SelectField("ledger.ticket.order.gradeLevel", AggFunc.NONE, "grade_level", "年级"),
                        new SelectField("ledger.id", AggFunc.COUNT, "refund_count", "退款笔数"),
                        new SelectField("ledger.amount", AggFunc.SUM, "refund_total", "退款总金额")
                ),
                whereFilters,
                List.of("ledger.ticket.order.gradeLevel"),
                havingFilters,
                List.of(new OrderSpec("refund_total", true)),
                List.of(),
                limit
        );
    }

    private DqlQuerySpec buildGradeOrderAggSpec(String q, Integer limit) {
        List<HavingCondition> havingFilters = new ArrayList<>();
        BigDecimal gteAmt = extractDecimal(AMOUNT_GTE_PATTERN, q);
        BigDecimal gtAmt = extractDecimal(AMOUNT_GT_PATTERN, q);
        if (gteAmt != null) {
            havingFilters.add(new HavingCondition(AggFunc.SUM, "order.paidAmount", FilterOp.GTE, gteAmt));
        } else if (gtAmt != null) {
            havingFilters.add(new HavingCondition(AggFunc.SUM, "order.paidAmount", FilterOp.GT, gtAmt));
        }
        return new DqlQuerySpec(
                QueryMode.STANDARD,
                "T3_AGG_GRADE_ORDER_HAVING",
                "按年级分组统计课件订单数与实付总额",
                "SELECT order.gradeLevel, COUNT(order.orderId), SUM(order.paidAmount) FROM order GROUP BY order.gradeLevel",
                "order",
                null,
                null,
                null,
                List.of(
                        new SelectField("order.gradeLevel", AggFunc.NONE, "grade_level", "年级"),
                        new SelectField("order.orderId", AggFunc.COUNT, "order_count", "订单数"),
                        new SelectField("order.paidAmount", AggFunc.SUM, "paid_total", "实付总额")
                ),
                List.of(),
                List.of("order.gradeLevel"),
                havingFilters,
                List.of(new OrderSpec("paid_total", true)),
                List.of(),
                limit
        );
    }

    private DqlQuerySpec buildApprovalLongPathSpec(String q, Long userId, Integer limit) {
        List<FilterCondition> filters = new ArrayList<>();
        if (q.contains("待审批") || q.contains("待处理")) {
            filters.add(new FilterCondition("approval.status", FilterOp.EQ, "PENDING"));
        } else if (q.contains("驳回") || q.contains("拒绝")) {
            filters.add(new FilterCondition("approval.status", FilterOp.EQ, "REJECTED"));
        } else if (q.contains("通过") || q.contains("同意")) {
            filters.add(new FilterCondition("approval.status", FilterOp.EQ, "APPROVED"));
        } else if (q.contains("超时") || q.contains("过期")) {
            filters.add(new FilterCondition("approval.status", FilterOp.EQ, "EXPIRED"));
        }
        String action = extractActionType(q);
        if (action != null) {
            filters.add(new FilterCondition("approval.actionType", FilterOp.EQ, action));
        }
        if (userId != null) {
            filters.add(new FilterCondition("approval.ticket.userId", FilterOp.EQ, userId));
        }

        return new DqlQuerySpec(
                QueryMode.STANDARD,
                "T4_APPROVAL_LONG_PATH_DETAIL",
                "基于外键属性化点号路径查询审批单及其工单、订单、网盘下载次数与执行流水（自动生成4表以上关联）",
                "SELECT approval.approvalId, approval.actionType, approval.status, approval.ticket.status, approval.ticket.order.courseTitle, approval.ticket.order.paidAmount, approval.ticket.order.delivery.downloadCount, approval.ledger.execStatus FROM approval",
                "approval",
                null,
                null,
                null,
                List.of(
                        new SelectField("approval.approvalId", AggFunc.NONE, "approval_id", "审批ID"),
                        new SelectField("approval.actionType", AggFunc.NONE, "action_type", "审批动作"),
                        new SelectField("approval.status", AggFunc.NONE, "approval_status", "审批状态"),
                        new SelectField("approval.rejectReason", AggFunc.NONE, "reject_reason", "驳回原因"),
                        new SelectField("approval.ticket.status", AggFunc.NONE, "ticket_status", "工单状态"),
                        new SelectField("approval.ticket.order.courseTitle", AggFunc.NONE, "course_title", "课件名称"),
                        new SelectField("approval.ticket.order.paidAmount", AggFunc.NONE, "paid_amount", "实付金额"),
                        new SelectField("approval.ticket.order.delivery.downloadCount", AggFunc.NONE, "download_count", "下载次数"),
                        new SelectField("approval.ledger.execStatus", AggFunc.NONE, "exec_status", "流水状态")
                ),
                filters,
                List.of(),
                List.of(),
                List.of(new OrderSpec("approval.approvalId", true)),
                List.of(),
                limit
        );
    }

    private DqlQuerySpec buildTicketStatusAggSpec(Integer limit) {
        return new DqlQuerySpec(
                QueryMode.STANDARD,
                "T5B_AGG_TICKET_BY_STATUS",
                "按工单状态分组统计工单数量",
                "SELECT ticket.status, COUNT(ticket.ticketId) FROM ticket GROUP BY ticket.status",
                "ticket",
                null,
                null,
                null,
                List.of(
                        new SelectField("ticket.status", AggFunc.NONE, "ticket_status", "工单状态"),
                        new SelectField("ticket.ticketId", AggFunc.COUNT, "ticket_count", "工单数量")
                ),
                List.of(),
                List.of("ticket.status"),
                List.of(),
                List.of(new OrderSpec("ticket_count", true)),
                List.of(),
                limit
        );
    }

    private DqlQuerySpec buildTicketDetailSpec(String q, Long userId, String grade, Integer limit) {
        List<FilterCondition> filters = new ArrayList<>();
        if (q.contains("待审批") || q.contains("挂起") || q.contains("待主管")) {
            filters.add(new FilterCondition("ticket.status", FilterOp.EQ, "PENDING_APPROVAL"));
        } else if (q.contains("驳回")) {
            filters.add(new FilterCondition("ticket.status", FilterOp.EQ, "REJECTED"));
        } else if (q.contains("完成")) {
            filters.add(new FilterCondition("ticket.status", FilterOp.EQ, "COMPLETED"));
        } else if (q.contains("超时")) {
            filters.add(new FilterCondition("ticket.status", FilterOp.EQ, "EXPIRED"));
        } else if (q.contains("执行中")) {
            filters.add(new FilterCondition("ticket.status", FilterOp.EQ, "EXECUTING"));
        }

        if (q.contains("退款")) {
            filters.add(new FilterCondition("ticket.intentType", FilterOp.EQ, "REFUND"));
        } else if (q.contains("补发") || q.contains("换发")) {
            filters.add(new FilterCondition("ticket.intentType", FilterOp.EQ, "REISSUE_DELIVERY"));
        } else if (q.contains("优惠券") || q.contains("补券")) {
            filters.add(new FilterCondition("ticket.intentType", FilterOp.EQ, "REISSUE_COUPON"));
        } else if (q.contains("咨询")) {
            filters.add(new FilterCondition("ticket.intentType", FilterOp.EQ, "CONSULT"));
        }

        Integer gteDownloads = extractInt(COUNT_GTE_PATTERN, q);
        Integer gtDownloads = extractInt(COUNT_GT_PATTERN, q);
        if (gteDownloads != null) {
            filters.add(new FilterCondition("ticket.order.delivery.downloadCount", FilterOp.GTE, gteDownloads));
        } else if (gtDownloads != null) {
            filters.add(new FilterCondition("ticket.order.delivery.downloadCount", FilterOp.GT, gtDownloads));
        }

        if (grade != null) {
            filters.add(new FilterCondition("ticket.order.gradeLevel", FilterOp.LIKE, "%" + grade + "%"));
        }
        if (userId != null) {
            filters.add(new FilterCondition("ticket.userId", FilterOp.EQ, userId));
        }

        return new DqlQuerySpec(
                QueryMode.STANDARD,
                "T5_TICKET_DETAIL",
                "查询售后工单及关联课件订单与网盘交付状态",
                "SELECT ticket.ticketId, ticket.userId, ticket.status, ticket.intentType, ticket.order.orderId, ticket.order.courseTitle, ticket.order.paidAmount, ticket.order.delivery.downloadCount FROM ticket",
                "ticket",
                null,
                null,
                null,
                List.of(
                        new SelectField("ticket.ticketId", AggFunc.NONE, "ticket_id", "工单ID"),
                        new SelectField("ticket.userId", AggFunc.NONE, "user_id", "买家ID"),
                        new SelectField("ticket.status", AggFunc.NONE, "ticket_status", "工单状态"),
                        new SelectField("ticket.intentType", AggFunc.NONE, "intent_type", "诉求类型"),
                        new SelectField("ticket.order.orderId", AggFunc.NONE, "order_id", "订单号"),
                        new SelectField("ticket.order.courseTitle", AggFunc.NONE, "course_title", "课件名称"),
                        new SelectField("ticket.order.paidAmount", AggFunc.NONE, "paid_amount", "实付金额"),
                        new SelectField("ticket.order.delivery.downloadCount", AggFunc.NONE, "download_count", "已下载次数")
                ),
                filters,
                List.of(),
                List.of(),
                List.of(new OrderSpec("ticket.ticketId", true)),
                List.of(),
                limit
        );
    }

    private DqlQuerySpec buildLedgerDetailSpec(String q, Integer limit) {
        List<FilterCondition> filters = new ArrayList<>();
        if (q.contains("成功")) {
            filters.add(new FilterCondition("ledger.execStatus", FilterOp.EQ, "SUCCESS"));
        } else if (q.contains("失败")) {
            filters.add(new FilterCondition("ledger.execStatus", FilterOp.EQ, "FAILED"));
        } else if (q.contains("处理中")) {
            filters.add(new FilterCondition("ledger.execStatus", FilterOp.EQ, "PROCESSING"));
        }

        String action = extractActionType(q);
        if (action != null) {
            filters.add(new FilterCondition("ledger.actionType", FilterOp.EQ, action));
        }

        BigDecimal gteAmt = extractDecimal(AMOUNT_GTE_PATTERN, q);
        BigDecimal gtAmt = extractDecimal(AMOUNT_GT_PATTERN, q);
        if (gteAmt != null) {
            filters.add(new FilterCondition("ledger.amount", FilterOp.GTE, gteAmt));
        } else if (gtAmt != null) {
            filters.add(new FilterCondition("ledger.amount", FilterOp.GT, gtAmt));
        }

        if (q.contains("重试")) {
            filters.add(new FilterCondition("ledger.retryCount", FilterOp.GT, 0));
        }

        return new DqlQuerySpec(
                QueryMode.STANDARD,
                "T6_LEDGER_DETAIL",
                "查询幂等资金与补发执行流水及关联订单名称",
                "SELECT ledger.id, ledger.idempotencyKey, ledger.actionType, ledger.amount, ledger.execStatus, ledger.externalTxNo, ledger.retryCount, ledger.ticket.order.courseTitle FROM ledger",
                "ledger",
                null,
                null,
                null,
                List.of(
                        new SelectField("ledger.id", AggFunc.NONE, "ledger_id", "流水ID"),
                        new SelectField("ledger.idempotencyKey", AggFunc.NONE, "idempotency_key", "幂等键"),
                        new SelectField("ledger.actionType", AggFunc.NONE, "action_type", "动作"),
                        new SelectField("ledger.amount", AggFunc.NONE, "amount", "终审金额"),
                        new SelectField("ledger.execStatus", AggFunc.NONE, "exec_status", "执行状态"),
                        new SelectField("ledger.externalTxNo", AggFunc.NONE, "external_tx_no", "外部流水号"),
                        new SelectField("ledger.retryCount", AggFunc.NONE, "retry_count", "重试次数"),
                        new SelectField("ledger.ticket.order.courseTitle", AggFunc.NONE, "course_title", "课件名称")
                ),
                filters,
                List.of(),
                List.of(),
                List.of(new OrderSpec("ledger.id", true)),
                List.of(),
                limit
        );
    }

    private DqlQuerySpec buildOrderDeliverySpec(String q, Long userId, String grade, Integer limit) {
        List<FilterCondition> filters = new ArrayList<>();
        Integer gteDownloads = extractInt(COUNT_GTE_PATTERN, q);
        Integer gtDownloads = extractInt(COUNT_GT_PATTERN, q);
        if (gteDownloads != null) {
            filters.add(new FilterCondition("order.delivery.downloadCount", FilterOp.GTE, gteDownloads));
        } else if (gtDownloads != null) {
            filters.add(new FilterCondition("order.delivery.downloadCount", FilterOp.GT, gtDownloads));
        }

        if (q.contains("失效") || q.contains("过期")) {
            filters.add(new FilterCondition("order.delivery.deliveryStatus", FilterOp.EQ, "LINK_EXPIRED"));
        } else if (q.contains("超限") || q.contains("上限")) {
            filters.add(new FilterCondition("order.delivery.deliveryStatus", FilterOp.EQ, "LIMIT_REACHED"));
        }

        BigDecimal gteAmt = extractDecimal(AMOUNT_GTE_PATTERN, q);
        BigDecimal gtAmt = extractDecimal(AMOUNT_GT_PATTERN, q);
        if (gteAmt != null) {
            filters.add(new FilterCondition("order.paidAmount", FilterOp.GTE, gteAmt));
        } else if (gtAmt != null) {
            filters.add(new FilterCondition("order.paidAmount", FilterOp.GT, gtAmt));
        }

        if (grade != null) {
            filters.add(new FilterCondition("order.gradeLevel", FilterOp.LIKE, "%" + grade + "%"));
        }
        if (userId != null) {
            filters.add(new FilterCondition("order.userId", FilterOp.EQ, userId));
        }

        return new DqlQuerySpec(
                QueryMode.STANDARD,
                "T7_ORDER_DELIVERY_DETAIL",
                "查询小红书课件订单与网盘交付明细（外键属性化关联 delivery）",
                "SELECT order.orderId, order.userId, order.courseTitle, order.gradeLevel, order.paidAmount, order.delivery.downloadCount, order.delivery.maxDownloads, order.delivery.deliveryStatus FROM order",
                "order",
                null,
                null,
                null,
                List.of(
                        new SelectField("order.orderId", AggFunc.NONE, "order_id", "订单号"),
                        new SelectField("order.userId", AggFunc.NONE, "user_id", "买家ID"),
                        new SelectField("order.courseTitle", AggFunc.NONE, "course_title", "课件名称"),
                        new SelectField("order.gradeLevel", AggFunc.NONE, "grade_level", "年级"),
                        new SelectField("order.paidAmount", AggFunc.NONE, "paid_amount", "实付金额"),
                        new SelectField("order.delivery.downloadCount", AggFunc.NONE, "download_count", "下载次数"),
                        new SelectField("order.delivery.maxDownloads", AggFunc.NONE, "max_downloads", "上限"),
                        new SelectField("order.delivery.deliveryStatus", AggFunc.NONE, "delivery_status", "网盘状态")
                ),
                filters,
                List.of(),
                List.of(),
                List.of(new OrderSpec("order.orderId", false)),
                List.of(),
                limit
        );
    }

    private DqlQuerySpec buildAuditLogSpec(String q, Integer limit) {
        List<FilterCondition> filters = new ArrayList<>();
        if (q.contains("安全") || q.contains("拦截") || q.contains("注入") || q.contains("越权")) {
            filters.add(new FilterCondition("audit.eventType", FilterOp.LIKE, "%SECURITY%"));
        } else if (q.contains("驳回")) {
            filters.add(new FilterCondition("audit.eventType", FilterOp.LIKE, "%REJECT%"));
        }

        return new DqlQuerySpec(
                QueryMode.STANDARD,
                "T8_AUDIT_SECURITY_LOG",
                "查询安全拦截与系统审计日志（仅 SUPERVISOR 主管可查）",
                "SELECT audit.id, audit.eventType, audit.ticketId, audit.ticket.order.courseTitle, audit.detail, audit.createdAt FROM audit",
                "audit",
                null,
                null,
                null,
                List.of(
                        new SelectField("audit.id", AggFunc.NONE, "audit_id", "日志ID"),
                        new SelectField("audit.eventType", AggFunc.NONE, "event_type", "事件类型"),
                        new SelectField("audit.ticketId", AggFunc.NONE, "ticket_id", "工单ID"),
                        new SelectField("audit.ticket.order.courseTitle", AggFunc.NONE, "course_title", "关联课件"),
                        new SelectField("audit.detail", AggFunc.NONE, "detail", "事件详情"),
                        new SelectField("audit.createdAt", AggFunc.NONE, "created_at", "发生时间")
                ),
                filters,
                List.of(),
                List.of(),
                List.of(new OrderSpec("audit.id", true)),
                List.of(),
                limit
        );
    }

    private String extractActionType(String q) {
        if (q.contains("退款")) return "REFUND";
        if (q.contains("补发") || q.contains("换发")) return "REISSUE_DELIVERY";
        if (q.contains("优惠券") || q.contains("补券")) return "REISSUE_COUPON";
        return null;
    }

    private Integer extractLimit(String q) {
        Matcher m = LIMIT_PATTERN.matcher(q);
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }

    private Long extractUserId(String q) {
        Matcher m = USER_ID_PATTERN.matcher(q);
        return m.find() ? Long.parseLong(m.group(1)) : null;
    }

    private String extractGrade(String q) {
        for (String g : GRADE_NAMES) {
            if (q.contains(g)) {
                return g;
            }
        }
        return null;
    }

    private Integer extractInt(Pattern p, String q) {
        Matcher m = p.matcher(q);
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }

    private BigDecimal extractDecimal(Pattern p, String q) {
        Matcher m = p.matcher(q);
        return m.find() ? new BigDecimal(m.group(1)) : null;
    }
}
