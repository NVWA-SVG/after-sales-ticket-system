package com.xhs.aftersales.controller;

import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.service.ApprovalService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/approvals")
public class ApprovalController {

    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    public record ApproveRequest(Long approverId, Map<String, Object> overrideParams) {}

    public record RejectRequest(Long approverId, @NotBlank(message = "rejectReason 不能为空") String rejectReason) {}

    @GetMapping
    public List<ApprovalTask> list(@RequestParam(required = false, defaultValue = "PENDING") String status) {
        return approvalService.listApprovals(status);
    }

    @GetMapping("/{approvalId}")
    public Map<String, Object> detail(@PathVariable Long approvalId) {
        return approvalService.getApprovalDetail(approvalId);
    }

    @PostMapping("/{approvalId}/approve")
    public Map<String, Object> approve(
            @PathVariable Long approvalId,
            @RequestBody(required = false) ApproveRequest request) {
        Long approverId = request != null ? request.approverId() : 9001L;
        Map<String, Object> overrideParams = request != null ? request.overrideParams() : null;
        return approvalService.approve(approvalId, approverId, overrideParams);
    }

    @PostMapping("/{approvalId}/reject")
    public Map<String, Object> reject(
            @PathVariable Long approvalId,
            @Valid @RequestBody RejectRequest request) {
        return approvalService.reject(approvalId, request.approverId(), request.rejectReason());
    }
}
