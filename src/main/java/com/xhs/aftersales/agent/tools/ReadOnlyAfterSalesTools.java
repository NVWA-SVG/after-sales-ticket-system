package com.xhs.aftersales.agent.tools;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xhs.aftersales.domain.entity.AfterSalesPolicy;
import com.xhs.aftersales.domain.entity.MockCourseOrder;
import com.xhs.aftersales.domain.entity.MockDeliveryRecord;
import com.xhs.aftersales.domain.enums.RiskLevel;
import com.xhs.aftersales.mapper.AfterSalesPolicyMapper;
import com.xhs.aftersales.mapper.MockCourseOrderMapper;
import com.xhs.aftersales.mapper.MockDeliveryRecordMapper;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ReadOnlyAfterSalesTools {

    private final MockCourseOrderMapper orderMapper;
    private final MockDeliveryRecordMapper deliveryMapper;
    private final AfterSalesPolicyMapper policyMapper;

    public ReadOnlyAfterSalesTools(
            MockCourseOrderMapper orderMapper,
            MockDeliveryRecordMapper deliveryMapper,
            AfterSalesPolicyMapper policyMapper) {
        this.orderMapper = orderMapper;
        this.deliveryMapper = deliveryMapper;
        this.policyMapper = policyMapper;
    }

    @ToolRisk(RiskLevel.LOW)
    public Map<String, Object> getOrderDetail(String orderId) {
        MockCourseOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            return Map.of("found", false, "orderId", orderId);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", true);
        result.put("orderId", order.getOrderId());
        result.put("userId", order.getUserId());
        result.put("courseTitle", order.getCourseTitle());
        result.put("gradeLevel", order.getGradeLevel());
        result.put("paidAmount", order.getPaidAmount());
        result.put("orderStatus", order.getOrderStatus());
        return result;
    }

    @ToolRisk(RiskLevel.LOW)
    public Map<String, Object> getDeliveryStatus(String orderId) {
        MockDeliveryRecord delivery = deliveryMapper.selectOne(
                new LambdaQueryWrapper<MockDeliveryRecord>().eq(MockDeliveryRecord::getOrderId, orderId)
        );
        if (delivery == null) {
            return Map.of("found", false, "orderId", orderId);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", true);
        result.put("orderId", delivery.getOrderId());
        result.put("netdiskUrl", delivery.getNetdiskUrl());
        result.put("extractCode", delivery.getExtractCode());
        result.put("downloadCount", delivery.getDownloadCount());
        result.put("maxDownloads", delivery.getMaxDownloads());
        result.put("deliveryStatus", delivery.getDeliveryStatus());
        return result;
    }

    @ToolRisk(RiskLevel.LOW)
    public List<Map<String, Object>> searchAfterSalesPolicy(String query) {
        List<AfterSalesPolicy> allPolicies = policyMapper.selectList(null);
        String q = query == null ? "" : query.toLowerCase();
        return allPolicies.stream()
                .sorted(Comparator.comparingInt((AfterSalesPolicy p) -> scorePolicy(p, q)).reversed())
                .limit(3)
                .map(p -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("policyCode", p.getPolicyCode());
                    item.put("category", p.getCategory());
                    item.put("title", p.getTitle());
                    item.put("content", p.getContent());
                    item.put("maxAutoAmount", p.getMaxAutoAmount());
                    return item;
                })
                .toList();
    }

    private int scorePolicy(AfterSalesPolicy policy, String query) {
        if (query.isBlank()) {
            return 0;
        }
        int score = 0;
        if (policy.getKeywords() != null) {
            for (String kw : policy.getKeywords().split(",")) {
                String trimmed = kw.trim().toLowerCase();
                if (!trimmed.isEmpty() && query.contains(trimmed)) {
                    score += 3;
                }
            }
        }
        if (policy.getTitle() != null && query.contains(policy.getTitle().toLowerCase())) {
            score += 2;
        }
        if ("SECURITY".equals(policy.getCategory())) {
            score += 1;
        }
        return score;
    }
}
