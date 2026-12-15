package com.xhs.aftersales.controller;

import com.xhs.aftersales.service.MockPaymentService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;

@RestController
@RequestMapping("/api/mock/payment")
public class MockPaymentController {

    private final MockPaymentService mockPaymentService;

    public MockPaymentController(MockPaymentService mockPaymentService) {
        this.mockPaymentService = mockPaymentService;
    }

    public record MockRefundRequest(String idempotencyKey, String actionType, BigDecimal amount) {}

    @PostMapping("/refund")
    public Map<String, Object> refund(@RequestBody MockRefundRequest request) {
        return mockPaymentService.executeRefundOrAction(
                request.idempotencyKey(),
                request.actionType(),
                request.amount()
        );
    }
}
